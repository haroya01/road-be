package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static com.haroya.road.catalog.fixture.CardBundles.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.catalog.api.CardCatalog;
import com.haroya.road.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0",
      "road.admin.approval-dir=build/approval-test"
    })
class CardDeskTest extends AdminWebTest {
  @Autowired CardCatalog catalog;
  Browser browser;

  @BeforeEach
  void setup() throws Exception {
    clock.set(start);
    var inside = new Browser(true);
    boolean fresh =
        "NEW"
            .equals(
                jdbc.queryForObject("select state from admin_operator where id=1", String.class));
    inside.approve(issue(fresh ? "INITIAL" : "RECOVER"), 200);
    inside.page();
    var passkey = new VirtualPasskey();
    for (String path : List.of("/enroll/register", "/enroll/confirm"))
      inside.exchange(path + "/verify", passkey.answer(inside.options(path), INTERNAL, true), 204);
    browser = new Browser(false);
    browser.exchange(
        "/admin/auth/verify", passkey.answer(browser.options("/admin/auth"), PUBLIC, true), 204);
    browser.page();
  }

  @AfterEach
  void clear() {
    jdbc.update("delete from catalog_cards where code=?", "Q1");
  }

  @Test
  void cardsAreLoadedPreviewedOpenedAndTakenDown() throws Exception {
    assertThat(browser.exchange("/admin/cards", null, 200)).contains("아직 올린 카드가 없습니다");
    browser.upload("/admin/cards/bundle", zip(files("Q1", "北浜駅", 0x336699)), 204);
    String page = browser.exchange("/admin/cards", null, 200);
    assertThat(page).contains("공개 전 1장", "北浜駅").doesNotContain("공개 중");
    var draft = catalog.entries().getFirst().draft();
    browser.exchange("/admin/cards/Q1/" + draft.cover(), null, 200);
    assertThat(browser.response.getHeaders().getFirst("Content-Type")).isEqualTo("image/jpeg");
    browser.exchange("/admin/cards/Q1/" + "0".repeat(64), null, 404);

    browser.exchange("/admin/cards", "code=Q1&action=OPEN", 303);
    assertThat(browser.exchange("/admin/cards", null, 200)).contains("공개 중 1장");
    browser.upload("/admin/cards/bundle", zip(files("Q1", "あと", 0x336699)), 204);
    assertThat(browser.exchange("/admin/cards", null, 200)).contains("공개 중인 카드를 바꿉니다");
    browser.exchange("/admin/cards", "code=Q1&action=DISCARD", 303);
    browser.exchange("/admin/cards", "code=Q1&action=CLOSE", 303);
    assertThat(browser.exchange("/admin/cards", null, 200)).contains("공개 전 1장");
    browser.exchange("/admin/cards", "code=Q1&action=DISCARD", 303);
    assertThat(catalog.entries()).isEmpty();
    assertThat(
            jdbc.queryForList("select action from admin_audit where reason='CARD'", String.class))
        .containsExactlyInAnyOrder(
            "CARD_LOAD", "CARD_OPEN", "CARD_LOAD", "CARD_DISCARD", "CARD_CLOSE", "CARD_DISCARD");
  }

  @Test
  void aBadBundleSaysWhatIsWrongAndNothingElseGetsThrough() throws Exception {
    var files = files("Q1", "北浜駅", 0);
    files.remove("Q1.jpg");
    assertThat(browser.upload("/admin/cards/bundle", zip(files), 400)).contains("missing photo");
    browser.upload("/admin/cards/bundle", "zip".getBytes(UTF_8), 400);
    browser.exchange("/admin/cards", "code=Q1&action=ERASE", 400);
    browser.exchange("/admin/cards", "code=Q1&action=OPEN&extra=1", 400);
    assertThat(catalog.entries()).isEmpty();
    var stranger = new Browser(false);
    stranger.upload("/admin/cards/bundle", zip(Map.of("cards.json", new byte[1])), 403);
    stranger.exchange("/admin/cards", null, 403);
  }
}
