package com.haroya.road.note;

import static com.haroya.road.note.CardMetaTest.CLOCK;
import static com.haroya.road.note.CardMetaTest.STATION;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.IMAGE_JPEG;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
import jakarta.persistence.EntityManager;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

abstract class CardScheduleFixture {
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  @MockitoSpyBean CardImageStore store;
  @Autowired EntityManager em;
  @Autowired QueryContracts contracts;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired TestClock clock;
  RestClient client;
  RestClient photos;
  private DeviceFixture devices;
  final List<String> authors = new ArrayList<>();
  String token;
  String authorMark;
  ObjectNode meta;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(CLOCK.instant());
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    photos = client.mutate().requestFactory(new JdkClientHttpRequestFactory()).build();
    token = register();
    meta =
        json.readTree(STATION)
            .asObject()
            .put("requestId", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
  }

  String register() throws Exception {
    var issued = DeviceFixture.issue(jdbc, "card" + UUID.randomUUID().toString().substring(0, 7));
    String bearer = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(UTF_8));
    devices.track(hash);
    if (authors.isEmpty()) authorMark = issued.path("mark").asString();
    authors.add(devices.idFor(hash).toString());
    return bearer;
  }

  @AfterEach
  void cleanup() {
    for (String author : authors)
      jdbc.update("DELETE FROM cards WHERE author=UUID_TO_BIN(?)", author);
    devices.close();
  }

  ResponseEntity<JsonNode> shared(String bearer, String cursor) {
    var call =
        client
            .get()
            .uri(
                builder ->
                    builder
                        .path("/api/cards/mine/shared")
                        .queryParamIfPresent("cursor", Optional.ofNullable(cursor))
                        .build());
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.retrieve().toEntity(JsonNode.class);
  }

  ResponseEntity<byte[]> photo(long id, String path) {
    return photos.get().uri("/api/cards/{id}/" + path, id).retrieve().toEntity(byte[].class);
  }

  static URI redirect(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(302);
    assertThat(response.getBody()).isNull();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    URI location = response.getHeaders().getLocation();
    assertThat(location.getQuery()).contains("X-Amz-Expires=300&", "X-Amz-Signature=");
    return location;
  }

  void missingPhoto(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(response.getHeaders().getLocation()).isNull();
    assertThat(json.readTree(response.getBody()).path("error").asString()).isEqualTo("not_found");
  }

  ResponseEntity<JsonNode> mine(String bearer) {
    var request = client.get().uri("/api/cards/mine");
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.retrieve().toEntity(JsonNode.class);
  }

  ResponseEntity<JsonNode> withdraw(String bearer, long id) {
    var request = client.delete().uri("/api/cards/{id}", id);
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.retrieve().toEntity(JsonNode.class);
  }

  static Collection<JsonNode> receipts(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return response.getBody().asArray().values();
  }

  int cards() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM cards WHERE author=UUID_TO_BIN(?)",
        Integer.class,
        authors.getFirst());
  }

  int images(long id) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM card_images WHERE card_id=?", Integer.class, id);
  }

  static byte[] jpeg(int width) throws IOException {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, 16, BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
    return bytes.toByteArray();
  }

  ResponseEntity<JsonNode> post(String bearer, int count) throws Exception {
    return post(bearer, count, photo(640, count));
  }

  private static byte[] photo(int width, int count) throws IOException {
    byte[] bytes = jpeg(width);
    return count == 12 ? Arrays.copyOf(bytes, 1_500_000) : bytes;
  }

  ResponseEntity<JsonNode> post(String bearer, int count, byte[] front) throws Exception {
    var parts = new LinkedMultiValueMap<String, HttpEntity<byte[]>>();
    var headers = new HttpHeaders();
    headers.setContentType(APPLICATION_JSON);
    parts.add("meta", new HttpEntity<>(json.writeValueAsBytes(meta), headers));
    parts.add("image", image("image", "card.jpg", front));
    for (int i = 0; i < count; i++)
      parts.add("backPhotos", image("backPhotos", "back-" + i + ".jpg", photo(10 + i, count)));
    var request = client.post().uri("/api/cards/schedules");
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.body(parts).retrieve().toEntity(JsonNode.class);
  }

  private static HttpEntity<byte[]> image(String part, String filename, byte[] bytes) {
    var headers = new HttpHeaders();
    headers.setContentType(IMAGE_JPEG);
    headers.setContentDispositionFormData(part, filename);
    return new HttpEntity<>(bytes, headers);
  }

  static JsonNode created(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    var receipt = response.getBody();
    assertThat(receipt.propertyNames())
        .containsExactlyInAnyOrder("id", "status", "publishAt", "hidden");
    assertThat(receipt.get("status").asString()).isEqualTo("scheduled");
    return receipt;
  }

  static void rejected(ResponseEntity<JsonNode> response, int code) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").isString()).isTrue();
  }
}
