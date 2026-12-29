package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@IntegrationTest
class CommunityApiTest extends CommunityApiFixture {
  private static final String FAMILY = "👨‍👩‍👧‍👦";

  @Test
  void returnsOnlyAnonymousItemFieldsAndStoresNormalizedText() throws Exception {
    var body = draft().put("body", "  ガ\n\n\n一駅  ").put("source", "official").put("parentId", 42);
    var item =
        created(
            contracts
                .capture("community-post-create", () -> post(author.token(), null, body))
                .value());
    assertThat(item)
        .isEqualTo(
            json.readTree(
                """
      {"id":%d,"parentId":null,"line":"72d0b41dc2","kind":"murmur","source":"user",
       "status":null,"body":"ガ\\n\\n一駅","createdAt":"%s","expiresAt":"%s",
       "agreements":0,"agreed":false,"replies":0,"mine":true,"originalPoster":false}
      """
                    .formatted(item.path("id").asLong(), NOW, END)));
    assertThat(
            jdbc.queryForObject(
                "SELECT body FROM community_posts WHERE id = ?",
                String.class,
                item.path("id").asLong()))
        .isEqualTo("ガ\n\n一駅");
  }

  @Test
  void requiresRegistrationOnBothPaths() throws Exception {
    for (Long parent : java.util.Arrays.asList(null, 42L)) {
      rejected(
          contracts.capture("community-post-anonymous", () -> post(null, parent, draft())).value(),
          401,
          "unauthorized");
      rejected(
          contracts
              .capture(
                  "community-post-unknown",
                  () -> post(UUID.randomUUID().toString(), parent, draft()))
              .value(),
          401,
          "unauthorized");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"delay", "stopped", "crowded", "resumed"})
  void allowsReportsWithoutText(String status) {
    var item = created(post(author.token(), null, service().put("status", status)));
    assertThat(item.path("status").asString()).isEqualTo(status);
    assertThat(item.path("kind").asString()).isEqualTo("service");
    assertThat(item.path("body").asString()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {80, 200})
  void countsExtendedGraphemes(int limit) {
    var draft = limit == 80 ? service() : draft();
    var full = FAMILY.repeat(limit);
    rejected(post(author.token(), null, draft.put("body", full + "a")), 400, "body_length");
    assertThat(created(post(author.token(), null, draft.put("body", full))).path("body").asString())
        .isEqualTo(full);
  }

  @Test
  void rejectsInvalidStatusBodyAndAccess() throws Exception {
    for (var bad :
        List.of(
            service().putNull("status"),
            service().put("status", "notice"),
            service().put("status", "normal"),
            draft().put("status", "delay"),
            draft().put("body", "  "),
            draft().put("body", "a\u200bb"))) {
      rejected(
          contracts
              .capture("community-post-invalid", () -> post(author.token(), null, bad))
              .value(),
          400,
          "body_length");
    }
    var mismatch = draft();
    mismatch.withObjectProperty("access").put("line", "abcdef");
    for (var bad :
        List.of(
            mismatch,
            draft().putNull("access"),
            draft().put("line", ""),
            draft().put("kind", "fake"),
            draft().putNull("body"))) {
      rejected(post(author.token(), null, bad), 403, "forbidden");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"新宿駅で停車", "３５．１２３、１３９．４５６", "-1.25 +120.1", "Ｓ００３７００", "s000001", "カタカナ駅"})
  void rejectsLocations(String body) {
    rejected(post(author.token(), null, draft().put("body", body)), 400, "location");
  }

  @Test
  void rejectsBannedWordsInPostsReportsAndReplies() {
    rejected(post(author.token(), null, draft().put("body", "死ね")), 400, "banned_words");
    rejected(post(author.token(), null, service().put("body", "死ね")), 400, "banned_words");
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    rejected(post(reader.token(), root, draft().put("body", "死ね")), 400, "banned_words");
  }

  @Test
  void acceptsTheFerryLineOnBothPaths() {
    var body = draft().put("line", "jr-miyajima");
    body.withObjectProperty("access").put("line", "jr-miyajima");
    long root = created(post(author.token(), null, body)).path("id").asLong();
    assertThat(created(post(reader.token(), root, body)).path("line").asString())
        .isEqualTo("jr-miyajima");
  }

  @Test
  void rejectsInvalidFieldTypesAndUnknownStatus() {
    for (var invalid :
        List.of(
            draft().put("status", 123),
            service().put("status", "fake"),
            draft().put("status", false))) {
      rejected(post(author.token(), null, invalid), 403, "forbidden");
    }
  }

  @Test
  void rejectsMissingAndMalformedAccessEvidence() {
    var invalid = draft();
    var access = invalid.withObjectProperty("access");
    access.put("event", "manual");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    access.put("event", "here").put("at", "yesterday");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    access.remove("at");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    rejected(post(author.token(), null, draft().put("body", 123)), 403, "forbidden");
  }

  @ParameterizedTest
  @CsvSource({"here,300", "riding,300", "alighted,86400"})
  void enforcesAccessWindow(String event, long seconds) {
    var draft = draft();
    var access = draft.withObjectProperty("access").put("event", event);
    for (var at : List.of(NOW.plusSeconds(60).plusNanos(1), NOW.minusSeconds(seconds))) {
      access.put("at", at.toString());
      rejected(post(author.token(), null, draft), 403, "forbidden");
    }
    access.put("at", NOW.plusSeconds(60).toString());
    CommunityDraft.from(draft, NOW);
    access.put("at", NOW.minusSeconds(seconds).plusNanos(1000).toString());
    created(post(author.token(), null, draft));
  }

  @Test
  void sharesCooldownAcrossThreadsAndKinds() throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    clock.set(NOW.plusSeconds(5).minusNanos(1000));
    rejected(
        contracts
            .capture("community-post-cooldown", () -> post(author.token(), null, service()))
            .value(),
        429,
        "cooldown");
    rejected(post(author.token(), root, draft()), 429, "cooldown");
    clock.set(NOW.plusSeconds(5));
    var reply = created(post(author.token(), root, draft()));
    assertThat(reply.path("originalPoster").asBoolean()).isTrue();
    rejected(post(author.token(), null, draft()), 429, "cooldown");
  }

  @Test
  void simultaneousFirstPostsCommitOnlyOnce() throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var attempts =
          List.of(draft(), service()).stream()
              .map(
                  body ->
                      executor.submit(
                          () -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return post(author.token(), null, body);
                          }))
              .toList();
      var first = attempts.getFirst().get(15, TimeUnit.SECONDS);
      var last = attempts.getLast().get(15, TimeUnit.SECONDS);
      rejected(first.getStatusCode().value() == 201 ? last : first, 429, "cooldown");
      created(first.getStatusCode().value() == 201 ? first : last);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM community_posts WHERE device_id = UUID_TO_BIN(?)",
                  Long.class,
                  author.id().toString()))
          .isOne();
    }
  }
}
