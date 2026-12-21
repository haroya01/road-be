package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptError.UNAVAILABLE;

import com.haroya.road.odpt.OdptTokens.Feed;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class OdptClient {
  private final ObjectMapper mapper;
  private final String standard;
  private final String challenge;
  private final JdkClientHttpRequestFactory factory;

  OdptClient(ObjectMapper mapper, String standard, String challenge, Duration timeout) {
    this.mapper = mapper;
    this.standard = standard;
    this.challenge = challenge;
    factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
    factory.setReadTimeout(timeout);
  }

  List<JsonNode> rows(Feed feed, String kind) {
    return get(feed, kind, null, null);
  }

  List<JsonNode> fares(Feed feed, String from, String to) {
    return get(feed, "RailwayFare", from, to);
  }

  private List<JsonNode> get(Feed feed, String kind, String from, String to) {
    var op = feed.operator();
    var url =
        UriComponentsBuilder.fromUriString(op.challenge() ? challenge : standard)
            .path("/odpt:" + kind)
            .queryParam("odpt:operator", "odpt.Operator:" + op.id());
    if (from != null) url.queryParam("odpt:fromStation", from).queryParam("odpt:toStation", to);
    if (!feed.available()) throw UNAVAILABLE.exception();
    String token = feed.token();
    int limit = from == null ? 8 << 20 : 64 << 10;
    try {
      var client =
          RestClient.builder()
              .requestFactory(
                  (uri, method) ->
                      factory.createRequest(
                          UriComponentsBuilder.fromUri(uri)
                              .queryParam("acl:consumerKey", "{key}")
                              .encode()
                              .buildAndExpand(token)
                              .toUri(),
                          method))
              .build();
      return client
          .get()
          .uri(url.build().encode().toUri())
          .exchange(
              (request, response) -> {
                int status = response.getStatusCode().value();
                if (status == 401 || status == 403) feed.deny();
                if (status != 200) throw UNAVAILABLE.exception();
                byte[] bytes = response.getBody().readNBytes(limit + 1);
                if (bytes.length > limit) throw UNAVAILABLE.exception();
                JsonNode json = mapper.readTree(bytes);
                if (!json.isArray() || json.size() > 5000) throw UNAVAILABLE.exception();
                var rows = new ArrayList<JsonNode>();
                for (JsonNode row : json) {
                  if (!row.isObject() || row.toString().contains(token))
                    throw UNAVAILABLE.exception();
                  if (row.path("odpt:operator")
                      .asString("odpt.Operator:" + op.id())
                      .equals("odpt.Operator:" + op.id())) rows.add(row);
                }
                return rows;
              });
    } catch (RuntimeException e) {
      throw UNAVAILABLE.exception();
    }
  }
}
