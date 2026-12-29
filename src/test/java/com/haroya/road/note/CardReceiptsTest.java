package com.haroya.road.note;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@IntegrationTest
class CardReceiptsTest extends CardScheduleFixture {
  @Test
  void mineReturnsOnlyDeviceReceiptsAtTheExactPublicationBoundary() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    var station = created(post(token, 1));
    var publishAt = Instant.parse(station.get("publishAt").asString());
    meta.put("requestId", UUID.randomUUID().toString()).put("kind", "story");
    var story = created(post(token, 1));
    created(post(register(), 1));

    clock.set(publishAt.minusMillis(1));
    story.asObject().put("status", "published");
    assertThat(receipts(contracts.capture("note-mine-list", () -> mine(token)).value()))
        .containsExactly(station, story);
    clock.set(publishAt);
    station.asObject().put("status", "published");
    assertThat(receipts(mine(token))).containsExactly(station, story);
    clock.set(publishAt.plusMillis(1));
    assertThat(receipts(mine(token))).containsExactly(station, story);
  }

  @Test
  void ownerSeesEverySharedCardWithItsPicturesBeforeAndAfterPublication() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 2).put("message", "雪の朝");
    var receipt = created(post(token, 2));
    long id = receipt.get("id").asLong();
    var scheduled = contracts.capture("note-shared-list", () -> shared(token, null)).value();
    assertThat(scheduled.getHeaders().getCacheControl()).isEqualTo("no-store");
    var item = scheduled.getBody().at("/items/0");
    assertThat(item.path("id").asLong()).isEqualTo(id);
    assertThat(item.path("status").asString()).isEqualTo("scheduled");
    assertThat(item.path("hidden").asBoolean()).isFalse();
    assertThat(item.path("message").asString()).isEqualTo("雪の朝");
    assertThat(item.path("stationIds").size()).isEqualTo(meta.path("stationIds").size());
    assertThat(item.path("backPhotoUrls").size()).isEqualTo(2);
    for (String url :
        List.of(
            item.path("thumbUrl").asString(),
            item.path("imageUrl").asString(),
            item.at("/backPhotoUrls/1").asString()))
      assertThat(
              client
                  .get()
                  .uri(URI.create(url))
                  .retrieve()
                  .toEntity(byte[].class)
                  .getStatusCode()
                  .value())
          .isEqualTo(200);
    missingPhoto(photo(id, "image"));
    assertThat(shared(register(), null).getBody().path("items").isEmpty()).isTrue();

    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    jdbc.update("UPDATE cards SET moderation_hidden=true WHERE id=?", id);
    var hidden = shared(token, null).getBody().at("/items/0");
    assertThat(hidden.path("status").asString()).isEqualTo("published");
    assertThat(hidden.path("hidden").asBoolean()).isTrue();
    assertThat(hidden.path("imageUrl").isString()).isTrue();

    assertThat(withdraw(token, id).getStatusCode().value()).isEqualTo(204);
    assertThat(
            contracts
                .capture("note-shared-empty", () -> shared(token, null))
                .value()
                .getBody()
                .path("items")
                .isEmpty())
        .isTrue();
    assertThat(
            contracts
                .capture("note-shared-anonymous", () -> shared("", null))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(401);
  }

  @Test
  void sharedCardsPageWithoutGapsOrRepeats() throws Exception {
    register();
    jdbc.update(
        """
        insert into cards(author,request_hash,fingerprint,kind,set_label,show_photos,back_photo_count,publish_at)
        with recursive ids(n) as (select 1 union all select n+1 from ids where n<512)
        select uuid_to_bin(?),random_bytes(32),random_bytes(32),'story','旅',false,0,
               timestampadd(minute,n,'2026-01-01') from ids
        """,
        authors.getLast());
    var ids = new HashSet<Long>();
    for (int i = 0; i < 13; i++) {
      meta.put("requestId", UUID.randomUUID().toString());
      ids.add(created(post(token, 0)).get("id").asLong());
    }
    var first = shared(token, null).getBody();
    assertThat(first.path("items").size()).isEqualTo(12);
    var next = first.path("nextCursor").asString();
    var captured = contracts.capture("note-shared-next", () -> shared(token, next));
    var second = captured.value().getBody();
    assertThat(second.path("nextCursor").isNull()).isTrue();
    var seen = new ArrayList<Long>();
    for (var page : List.of(first, second))
      page.path("items").forEach(item -> seen.add(item.path("id").asLong()));
    assertThat(seen).hasSize(13).containsExactlyInAnyOrderElementsOf(ids);

    var cursor = CardCursor.decode(next);
    var author = jdbc.queryForObject("select uuid_to_bin(?)", byte[].class, authors.getFirst());
    var plan =
        jdbc.queryForMap(
            "EXPLAIN " + captured.queries().get(1).sql(),
            author,
            cursor.publishAt(),
            cursor.publishAt(),
            cursor.id(),
            13);
    assertThat(plan).containsEntry("key", "cards_author_publication");
    assertThat(String.valueOf(plan.get("Extra"))).doesNotContain("filesort");
  }
}
