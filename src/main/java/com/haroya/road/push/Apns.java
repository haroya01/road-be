package com.haroya.road.push;

import com.haroya.road.device.api.ApplePush;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
final class Apns implements AutoCloseable {
  enum Result {
    SENT,
    GONE,
    RETRY,
    FAILED,
    DENIED
  }

  record Message(String id, String title, String body, String link) {}

  private record Bearer(String value, Instant issued) {}

  private final ApplePush apple;
  private final Clock clock;
  private final JsonMapper json;
  private final String production;
  private final String sandbox;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_2)
          .connectTimeout(Duration.ofSeconds(5))
          .build();
  private final Semaphore streams = new Semaphore(100);
  private Bearer bearer;

  Apns(
      ApplePush apple,
      Clock clock,
      JsonMapper json,
      @Value("${push.production:https://api.push.apple.com}") String production,
      @Value("${push.sandbox:https://api.sandbox.push.apple.com}") String sandbox) {
    this.apple = apple;
    this.clock = clock;
    this.json = json;
    this.production = production;
    this.sandbox = sandbox;
  }

  synchronized String bearer() {
    var now = clock.instant();
    if (bearer == null || !now.isBefore(bearer.issued().plus(Duration.ofMinutes(40))))
      bearer = apple.providerToken(now).map(value -> new Bearer(value, now)).orElse(null);
    return bearer == null ? null : bearer.value();
  }

  synchronized void renew() {
    bearer = null;
  }

  List<Result> send(Message message, List<PushDevice.Address> devices) {
    String token = bearer();
    if (token == null) return devices.stream().map(d -> Result.DENIED).toList();
    var alert = Map.of("title", message.title(), "body", message.body());
    var aps = Map.of("alert", alert, "sound", "default");
    byte[] payload =
        json.writeValueAsBytes(
            message.link() == null
                ? Map.of("aps", aps)
                : Map.of("aps", aps, "link", message.link()));
    var calls =
        devices.stream()
            .map(
                d ->
                    call(
                        request(d, token, apple.topic(), "alert", Duration.ofDays(1), payload)
                            .header("apns-collapse-id", message.id())))
            .toList();
    return calls.stream().map(CompletableFuture::join).toList();
  }

  Result start(LiveCard card, PushDevice.Address device) {
    String token = bearer();
    if (token == null) return Result.DENIED;
    return call(request(
            device,
            token,
            apple.topic() + ".push-type.liveactivity",
            "liveactivity",
            card.deliverable(),
            json.writeValueAsBytes(card.payload(clock.instant()))))
        .join();
  }

  private HttpRequest.Builder request(
      PushDevice.Address device,
      String token,
      String topic,
      String type,
      Duration wait,
      byte[] payload) {
    return HttpRequest.newBuilder(
            URI.create((device.sandbox() ? sandbox : production) + "/3/device/" + device.token()))
        .timeout(Duration.ofSeconds(10))
        .header("authorization", "bearer " + token)
        .header("apns-topic", topic)
        .header("apns-push-type", type)
        .header("apns-priority", "10")
        .header("apns-expiration", Long.toString(clock.instant().plus(wait).getEpochSecond()))
        .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
  }

  private CompletableFuture<Result> call(HttpRequest.Builder request) {
    streams.acquireUninterruptibly();
    return http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray())
        .handle((response, failure) -> failure == null ? result(response) : Result.RETRY)
        .whenComplete((result, failure) -> streams.release());
  }

  private Result result(HttpResponse<byte[]> response) {
    int status = response.statusCode();
    if (status == 200) return Result.SENT;
    if (status == 410) return Result.GONE;
    if (status == 429 || status >= 500) return Result.RETRY;
    return switch (reason(response.body())) {
      case "BadDeviceToken", "DeviceTokenNotForTopic", "Unregistered" -> Result.GONE;
      case "ExpiredProviderToken" -> {
        renew();
        yield Result.RETRY;
      }
      default -> status == 403 ? Result.DENIED : Result.FAILED;
    };
  }

  private String reason(byte[] body) {
    try {
      return json.readTree(body).path("reason").asString("");
    } catch (JacksonException invalid) {
      return "";
    }
  }

  @Override
  public void close() {
    http.shutdownNow();
  }
}
