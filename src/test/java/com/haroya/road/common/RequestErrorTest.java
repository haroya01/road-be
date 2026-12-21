package com.haroya.road.common;

import static java.net.http.HttpRequest.BodyPublishers.concat;
import static java.net.http.HttpRequest.BodyPublishers.ofByteArray;
import static java.net.http.HttpRequest.BodyPublishers.ofString;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class RequestErrorTest {
  private static final int FILE_LIMIT = 1_500_000;
  private static final int REQUEST_LIMIT = 13 * FILE_LIMIT + 65_536;
  private static final String BOUNDARY = UUID.randomUUID().toString();
  private static final String MULTIPART = "multipart/form-data; boundary=" + BOUNDARY;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired QueryContracts contracts;

  @ParameterizedTest
  @ValueSource(ints = {FILE_LIMIT - 1, FILE_LIMIT, FILE_LIMIT + 1})
  void fileLimit(int size) throws Exception {
    var response = upload(multipart(1, size, 0));
    if (size > FILE_LIMIT) assertError(response, 413, "too_large");
    else assertImages(response, 1);
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 1})
  void requestLimitIncludesHeadersAndMetadata(int delta) throws Exception {
    int padding = REQUEST_LIMIT + delta - (int) multipart(13, FILE_LIMIT, 0).contentLength();
    var body = multipart(13, FILE_LIMIT, padding);
    assertThat(body.contentLength()).isEqualTo(REQUEST_LIMIT + delta);
    var response = upload(body);
    if (delta > 0) assertError(response, 413, "too_large");
    else assertImages(response, 13);
  }

  @Test
  void rejectsOversizeWithoutContentLength() throws Exception {
    var body = multipart(13, FILE_LIMIT, 65_536);
    assertError(upload(HttpRequest.BodyPublishers.fromPublisher(body)), 413, "too_large");
  }

  @Test
  void rejectsDeclaredOversizeBeforeReceivingBody() throws Exception {
    assertRejectedBeforeEnd(REQUEST_LIMIT + 1, 0);
  }

  @Test
  void rejectsOversizeFileWhileThePartIsStillOpen() throws Exception {
    assertRejectedBeforeEnd(REQUEST_LIMIT, FILE_LIMIT + 16_384);
  }

  private void assertRejectedBeforeEnd(int declaredLength, int sentFileBytes) throws Exception {
    try (var socket = new Socket("localhost", port)) {
      socket.setSoTimeout(5000);
      var headers =
          "POST /test/upload HTTP/1.1\r\nHost: localhost\r\nContent-Type: "
              + MULTIPART
              + "\r\nContent-Length: "
              + declaredLength
              + "\r\n\r\n";
      var output = socket.getOutputStream();
      output.write(headers.getBytes(StandardCharsets.US_ASCII));
      if (sentFileBytes > 0) {
        output.write(
            ("--" + BOUNDARY + fileHeaders("image", "card.jpg"))
                .getBytes(StandardCharsets.US_ASCII));
        output.write(new byte[sentFileBytes]);
      }
      var reader =
          new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
      assertThat(reader.readLine()).startsWith("HTTP/1.1 413 ");
    }
  }

  @ParameterizedTest
  @CsvSource({"12,1", "13,1", "14,1", "14,1500000"})
  void countsMetadataInAdditionToPhotos(int photos, int size) throws Exception {
    var response = upload(multipart(photos, size, 0));
    if (photos > 13) assertError(response, 413, "too_large");
    else assertImages(response, photos);
  }

  @Test
  void missingImage() throws Exception {
    assertError(upload(multipart(0, 0, 0)), 400, "missing_part");
  }

  @Test
  void missingBoundary() throws Exception {
    assertError(
        send(
            request("/test/upload")
                .header("Content-Type", "multipart/form-data")
                .POST(ofString("broken"))),
        400,
        "body_unreadable");
  }

  @ParameterizedTest
  @ValueSource(strings = {"{", "{\"count\":\"invalid\"}"})
  void unreadableJson(String body) throws Exception {
    assertError(
        send(request("/test/json").header("Content-Type", "application/json").POST(ofString(body))),
        400,
        "body_unreadable");
  }

  @Test
  void parameterTypeMismatch() throws Exception {
    assertError(send(request("/test/number?value=invalid")), 400, "type_mismatch");
  }

  @Test
  void missingParameter() throws Exception {
    assertError(send(request("/test/number")), 400, "missing_parameter");
  }

  @Test
  void unsupportedContentType() throws Exception {
    assertError(
        send(request("/test/json").header("Content-Type", "text/plain").POST(ofString("invalid"))),
        415,
        "unsupported_media_type");
  }

  @Test
  void unsupportedMethod() throws Exception {
    var response = send(request("/test/json"));
    assertError(response, 405, "method_not_allowed");
    assertThat(response.headers().firstValue("Allow")).contains("POST");
  }

  private BodyPublisher multipart(int photos, int size, int padding) {
    var parts = new ArrayList<BodyPublisher>();
    parts.add(
        ofString(
            "--"
                + BOUNDARY
                + "\r\nContent-Disposition: form-data; name=\"meta\"\r\n"
                + "Content-Type: application/json\r\n\r\n{\"count\":"
                + photos
                + "}"
                + " ".repeat(padding)));
    var bytes = new byte[size];
    for (int i = 0; i < photos; i++) {
      var name = i == 0 ? "image" : "backPhotos";
      var filename = i == 0 ? "card.jpg" : "back-" + (i - 1) + ".jpg";
      parts.add(ofString("\r\n--" + BOUNDARY + fileHeaders(name, filename)));
      parts.add(ofByteArray(bytes));
    }
    parts.add(ofString("\r\n--" + BOUNDARY + "--\r\n"));
    return concat(parts.toArray(BodyPublisher[]::new));
  }

  private String fileHeaders(String name, String filename) {
    return ("\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
            + "Content-Type: image/jpeg\r\n\r\n")
        .formatted(name, filename);
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
        .timeout(Duration.ofSeconds(30));
  }

  private HttpResponse<String> upload(BodyPublisher body) throws Exception {
    return send(request("/test/upload").header("Content-Type", MULTIPART).POST(body));
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      return contracts
          .capture(
              "common-request",
              () -> client.send(request.build(), HttpResponse.BodyHandlers.ofString()))
          .value();
    }
  }

  private void assertImages(HttpResponse<String> response, int photos) {
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(Integer.toString(photos));
  }

  @Test
  void numericDetailPreventsDecodingTheWholeStringDictionary() {
    var body = JSON.createObjectNode().put("error", "nickname_length").put("max", 12);
    assertThat(boardError(body)).isEmpty();
  }

  private String boardError(JsonNode body) {
    return body.valueStream().allMatch(JsonNode::isString) ? body.path("error").asString() : "";
  }

  private void assertError(HttpResponse<String> response, int status, String code) {
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/json"));
    var body = JSON.readTree(response.body());
    assertThat(body).isEqualTo(JSON.createObjectNode().put("error", code));
    assertThat(boardError(body)).isEqualTo(code);
  }
}
