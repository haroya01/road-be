package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@IntegrationTest
class CommunityFeedTest extends CommunityApiFixture {
  @Test
  void feedCombinesAnonymousItemsAndOnlyFirstPageOfficialTallies() throws Exception {
    long service = reportId();
    long root = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    long reply = publish(reader, root);
    publish(author, root);
    tally(agree(reader, service + "/agreement", true), 1, true);
    tally(agree(author, service + "/agreement", true), 2, true);
    tally(agree(author, official(LINE, ISSUED), true), 1, true);
    tally(agree(reader, official(LINE, ISSUED), true), 2, true);
    tally(agree(author, official(LINE, NOW), true), 1, true);
    tally(agree(author, official("9e3fb91cbf", ISSUED), true), 1, true);

    var feed =
        contracts
            .capture("community-feed-page", () -> get(reader, "?lines=abcdef," + LINE))
            .value()
            .getBody();
    assertThat(feed.propertyNames()).containsExactlyInAnyOrder("items", "next", "official");
    assertThat(feed.path("next").isNull()).isTrue();
    assertThat(feed.path("items").size()).isEqualTo(2);
    var first = feed.at("/items/0");
    assertThat(first.path("id").asLong()).isEqualTo(root);
    assertThat(first.path("mine").asBoolean()).isTrue();
    assertThat(first.path("replies").asInt()).isEqualTo(2);
    assertThat(feed.at("/items/1"))
        .isEqualTo(
            json.readTree(
                """
      {"id":%d,"parentId":null,"line":"72d0b41dc2","kind":"service","source":"user",
       "status":"delay","body":"","createdAt":"%s","expiresAt":"%s",
       "agreements":2,"agreed":true,"replies":0,"mine":false,"originalPoster":false}
      """
                    .formatted(service, NOW, END)));
    assertThat(feed.path("official"))
        .isEqualTo(
            json.readTree(
                """
        [{"line":"72d0b41dc2","issuedAt":"%s","agreements":1,"agreed":false},
         {"line":"72d0b41dc2","issuedAt":"%s","agreements":2,"agreed":true}]
        """
                    .formatted(NOW, ISSUED)));
    var replies = page(author, "/" + root + "/replies");
    assertThat(replies.at("/items/0/mine").asBoolean()).isTrue();
    assertThat(replies.at("/items/0/originalPoster").asBoolean()).isFalse();
    assertThat(replies.at("/items/1/id").asLong()).isEqualTo(reply);
    assertThat(replies.at("/items/1/originalPoster").asBoolean()).isTrue();
    assertThat(replies.at("/items/1/mine").asBoolean()).isFalse();
    assertThat(replies.path("official").size()).isZero();
    assertThat(page(reader, "?kind=murmur").path("official").size()).isZero();
    assertThat(page(reader, "?before=" + root).path("official").size()).isZero();
    assertThat(page(reader, "?lines=abcdef").path("items").size()).isZero();
    var guest =
        contracts
            .capture("community-feed-service", () -> get(null, "?kind=service"))
            .value()
            .getBody();
    assertThat(guest.path("items").size()).isOne();
    assertThat(guest.at("/items/0/agreements").asInt()).isEqualTo(2);
    assertThat(guest.at("/items/0/replies").asInt()).isZero();
    assertThat(guest.at("/items/0/agreed").asBoolean()).isFalse();
    assertThat(guest.path("official").size()).isEqualTo(3);
    rejected(get(reader, "/" + reply + "/replies"), 404, "not_found");
    rejected(get(reader, "/" + service + "/replies"), 404, "not_found");
    rejected(get(reader, "?before=bad"), 400, "type_mismatch");
  }

  @Test
  void feedHonorsTheSameMicrosecondWindowEvenWithoutItems() {
    long root = publish(author, null);
    publish(reader, root);
    tally(agree(reader, official(LINE, NOW), true), 1, true);
    clock.set(NOW.minusNanos(1000));
    assertThat(page(null, "").path("items").size()).isZero();
    assertThat(page(null, "").path("official").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
    clock.set(END.minusNanos(1000));
    assertThat(page(null, "").at("/items/0/replies").asInt()).isOne();
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    assertThat(page(null, "?kind=service").path("official").size()).isOne();
    clock.set(END);
    assertThat(page(reader, "").path("items").size()).isZero();
    assertThat(page(reader, "").path("official").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void feedSkipsAnEntireBlockedPageBeforeLimiting(boolean replies) throws Exception {
    Long root = replies ? publish(reader, null) : null;
    String path = replies ? "/" + root + "/replies" : "";
    var visible = new ArrayList<Long>();
    var unwanted = new ArrayList<Long>();
    for (int i = 0; i < 61; i++) {
      clock.set(NOW.plusSeconds((i + 1) * 5L));
      if (i > 0 && i <= 30) unwanted.add(publish(author, root));
      else visible.add(publish(reader, root));
    }
    clock.set(NOW.plusSeconds(310));
    noContent(report(reader, publish(author, root), "spam"));
    noContent(block(reader, unwanted.getFirst()));
    var first =
        contracts
            .capture(
                replies ? "community-feed-replies" : "community-feed-full", () -> get(reader, path))
            .value()
            .getBody();
    assertThat(first.path("items").size()).isEqualTo(30);
    for (int i = 0; i < 30; i++)
      assertThat(first.path("items").path(i).path("id").asLong()).isEqualTo(visible.get(30 - i));
    assertThat(first.path("next").asLong()).isEqualTo(visible.get(1));
    var last = page(reader, path + "?before=" + visible.get(1));
    assertThat(last.path("items").size()).isOne();
    assertThat(last.at("/items/0/id").asLong()).isEqualTo(visible.getFirst());
    assertThat(last.path("next").isNull()).isTrue();
    if (replies) assertThat(page(reader, "").at("/items/0/replies").asInt()).isEqualTo(31);
  }

  @ParameterizedTest
  @ValueSource(strings = {"anonymous", "report"})
  void feedAppliesPersonalFiltersToParentsAndCounts(String filter) throws Exception {
    long root = publish(author, null);
    long mine = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    long reply = publish(author, mine);
    publish(reader, root);
    switch (filter) {
      case "anonymous" -> noContent(block(reader, root));
      default -> {
        noContent(report(reader, root, "spam"));
        noContent(report(reader, reply, "spam"));
      }
    }
    var feed = page(reader, "");
    assertThat(feed.path("items").size()).isOne();
    assertThat(feed.at("/items/0/id").asLong()).isEqualTo(mine);
    assertThat(feed.at("/items/0/replies").asInt()).isZero();
    assertThat(page(reader, "/" + mine + "/replies").path("items").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    assertThat(page(null, "").at("/items/0/replies").asInt()).isOne();
  }

  @Test
  void blockingAKnownPersonDoesNotRevealWhichAnonymousPostsTheyWrote() {
    long root = publish(author, null);
    long mine = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    publish(author, mine);
    var feed = page(reader, "");
    var replies = page(reader, "/" + mine + "/replies");
    var thread = page(reader, "/" + root + "/replies");
    blockAuthor();
    assertThat(page(reader, "")).isEqualTo(feed);
    assertThat(page(reader, "/" + mine + "/replies")).isEqualTo(replies);
    assertThat(page(reader, "/" + root + "/replies")).isEqualTo(thread);
    noContent(report(reader, root, "spam"));
  }
}
