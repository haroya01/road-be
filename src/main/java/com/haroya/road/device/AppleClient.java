package com.haroya.road.device;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.haroya.road.common.ApiException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

@Component
final class AppleClient implements AutoCloseable {
  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private final AppleSecrets secrets;
  private final Clock clock;
  private final AppleSigning signing;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
  private final Semaphore slots = new Semaphore(6);

  AppleClient(AppleSecrets secrets, Clock clock, AppleSigning signing) {
    this.signing = signing;
    this.secrets = secrets;
    this.clock = clock;
  }

  static ApiException unavailable() {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "apple_unavailable");
  }

  JsonNode keys() {
    return json(call("keys", null, null));
  }

  Optional<JsonNode> exchange(String code) {
    var key = signing.current();
    if (key == null) return Optional.empty();
    try {
      byte[] response =
          call(
              "token", "grant_type=authorization_code&code=" + URLEncoder.encode(code, UTF_8), key);
      return Optional.of(json(response));
    } catch (ApiException failure) {
      if (failure.status() != HttpStatus.SERVICE_UNAVAILABLE) throw failure;
      return Optional.empty();
    }
  }

  void revoke(byte[] ciphertext, AppleSigning.Key key) {
    call(
        "revoke",
        "token_type_hint=refresh_token&token=" + URLEncoder.encode(secrets.open(ciphertext), UTF_8),
        key);
  }

  private static JsonNode json(byte[] data) {
    try {
      return JSON.readTree(data);
    } catch (JacksonException invalid) {
      throw unavailable();
    }
  }

  private byte[] call(String endpoint, String form, AppleSigning.Key key) {
    if (secrets.base.isEmpty() || !slots.tryAcquire()) throw unavailable();
    try {
      var request =
          HttpRequest.newBuilder(URI.create(secrets.base + "/auth/" + endpoint))
              .timeout(Duration.ofSeconds(2));
      if (form != null) {
        String body =
            "client_id="
                + secrets.bundle
                + "&client_secret="
                + signing.clientSecret(key, clock.instant().getEpochSecond())
                + "&"
                + form;
        request
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body));
      }
      var future = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray());
      HttpResponse<byte[]> response;
      try {
        response = future.get(2, TimeUnit.SECONDS);
      } catch (TimeoutException | InterruptedException e) {
        future.cancel(true);
        throw e;
      }
      if (response.statusCode() == 200) {
        if (key != null) signing.result(key, true);
        return response.body();
      }
      if (key != null
          && (response.statusCode() == 401
              || response.statusCode() == 403
              || (response.statusCode() == 400
                  && "invalid_client".equals(json(response.body()).path("error").asString(""))))) {
        signing.result(key, false);
        throw unavailable();
      }
      if (endpoint.equals("token")
          && response.statusCode() == 400
          && "invalid_grant".equals(json(response.body()).path("error").asString("")))
        throw ApiException.unauthorized();
      throw unavailable();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw unavailable();
    } catch (GeneralSecurityException invalid) {
      signing.result(key, false);
      throw unavailable();
    } catch (TimeoutException | ExecutionException failure) {
      throw unavailable();
    } finally {
      slots.release();
    }
  }

  @Override
  public void close() {
    http.shutdownNow();
  }
}
