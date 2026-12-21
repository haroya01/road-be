package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.RequestOutput;
import com.haroya.road.support.TestClock;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class RequestLogTest {
  private static final String HEADER = "X-Request-Id";
  private static final String FORGED = "r_0123456789ab4cde8fedcba987654321";
  @LocalServerPort int port;
  @Autowired TestClock clock;
  @Autowired JsonMapper json;

  RestClient client;

  @BeforeEach
  void setup() {
    clock.set(Instant.parse("2028-02-01T00:00:00Z"));
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
  }

  private ResponseEntity<String> get(String path) {
    return client
        .get()
        .uri(path)
        .header(HEADER, FORGED, "private-note,other")
        .retrieve()
        .toEntity(String.class);
  }

  @ParameterizedTest
  @CsvSource({
    "/api/me,401,unauthorized,INFO",
    "/test/number?value=private-note,400,type_mismatch,INFO",
    "/test/json,405,method_not_allowed,INFO",
    "/private-note,404,http_4xx,INFO",
    "/test/fail,500,internal_error,ERROR",
    "/test/unavailable,503,other,ERROR",
    "/test/odpt,503,odpt_unavailable,WARN",
    "/api/seasons/current,503,season_unavailable,WARN"
  })
  void completion(String path, int status, String code, String level) throws Exception {
    try (var output = new RequestOutput()) {
      var response = get(path);
      assertThat(response.getStatusCode().value()).isEqualTo(status);
      var event = output.find(response.getHeaders().get(HEADER), status);
      assertThat(event.get("method").asString()).isEqualTo("GET");
      assertThat(event.get("error_code").asString()).isEqualTo(code);
      if (level.equals("INFO") && (event.has("slow_http") || event.has("slow_sql"))) level = "WARN";
      assertThat(event.get("level").asString()).isEqualTo(level);
      assertThat(event.has("fault")).isEqualTo(level.equals("ERROR"));
      assertThat(event.has("site")).isEqualTo(level.equals("ERROR"));
      if (status == 500) {
        assertThat(json.readTree(response.getBody()))
            .isEqualTo(json.createObjectNode().put("error", "internal_error"));
        assertThat(event.get("fault").asString()).isEqualTo("db_connection");
        assertThat(event.get("site").asString()).startsWith("common.web.ProbeController#fail:");
        assertThat(event.get("route").asString()).isEqualTo(path);
      }
      if (status == 404) assertThat(event.get("route").asString()).isEqualTo("UNMATCHED");
      output.excludes(FORGED);
      output.excludes("private-note");
    }
  }

  @Test
  void concurrentRequestsKeepOnlyTheirOwnContextAndSql() throws Exception {
    try (var output = new RequestOutput();
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var responses =
          IntStream.range(0, 20)
              .mapToObj(
                  i ->
                      pool.submit(
                          () ->
                              get(
                                  i % 2 == 0
                                      ? "/test/context/private-note"
                                      : "/api/seasons/current")))
              .toList();
      var ids = new HashSet<String>();
      for (var future : responses) {
        var response = future.get();
        int status = response.getStatusCode().value();
        var event = output.find(response.getHeaders().get(HEADER), status);
        String id = event.get("request_id").asString();
        assertThat(ids.add(id)).isTrue();
        assertThat(event.get("sql_count").asInt()).isEqualTo(status == 200 ? 0 : 2);
        if (status == 200) {
          assertThat(json.readTree(response.getBody()))
              .isEqualTo(json.createObjectNode().put("request_id", id));
          assertThat(event.get("route").asString()).isEqualTo("/test/context/{value}");
        }
      }
      output.excludes(FORGED);
      output.excludes("private-note");
    }
  }

  @Test
  void asyncDispatchAndNextCaptureAreIndependent() throws Exception {
    String id;
    try (var output = new RequestOutput()) {
      var response = get("/test/async");
      id = output.find(response.getHeaders().get(HEADER), 200).get("request_id").asString();
    }
    try (var output = new RequestOutput()) {
      var response = get("/actuator/health");
      assertThat(output.find(response.getHeaders().get(HEADER), 200).get("route").asString())
          .isEqualTo("/actuator/health");
      output.excludes(id);
    }
  }

  @Test
  void rejectedBeforeBody() throws Exception {
    try (var output = new RequestOutput()) {
      var ids = new ArrayList<String>();
      try (var socket = new Socket("localhost", port)) {
        socket.setSoTimeout(5000);
        socket
            .getOutputStream()
            .write(
                ("POST /test/upload HTTP/1.1\r\nHost: localhost\r\nContent-Type: multipart/form-data; boundary=x\r\nContent-Length: 19565537\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
        var reader =
            new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        assertThat(reader.readLine()).startsWith("HTTP/1.1 413 ");
        for (String line; !(line = reader.readLine()).isEmpty(); ) {
          if (line.regionMatches(true, 0, HEADER + ":", 0, HEADER.length() + 1))
            ids.add(line.substring(HEADER.length() + 1).strip());
        }
      }
      var event = output.find(ids, 413);
      assertThat(event.get("error_code").asString()).isEqualTo("too_large");
      assertThat(event.get("route").asString()).isEqualTo("UNMATCHED");
    }
  }

  @Test
  void findsOnlyTheReported429ByItsResponseHeaderInEncodedOutput() throws Exception {
    try (var output = new RequestOutput()) {
      var before = get("/test/async");
      var reported = get("/test/limited");
      var after = get("/test/limited");
      assertThat(reported.getStatusCode().value()).isEqualTo(429);
      assertThat(json.readTree(reported.getBody()).get("seconds").asInt()).isEqualTo(60);
      output.find(before.getHeaders().get(HEADER), 200);
      output.find(after.getHeaders().get(HEADER), 429);
      var line = output.find(reported.getHeaders().get(HEADER), 429);
      assertThat(line.get("error_code").asString()).isEqualTo("rename_cooldown");
      assertThat(line.get("route").asString()).isEqualTo("/test/limited");
      assertThat(line.get("sql_count").asInt()).isZero();
      assertThat(line.has("seconds")).isFalse();
      assertThat(line.get("request_id").asString())
          .isNotEqualTo(after.getHeaders().getFirst(HEADER));
      output.excludes(FORGED);
    }
  }
}
