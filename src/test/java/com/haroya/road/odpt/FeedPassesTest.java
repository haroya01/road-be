package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.api.FeedAccess;
import com.haroya.road.support.TestClock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class FeedPassesTest {
  private static final Instant NOW = Instant.parse("2026-12-23T03:41:07Z");
  private final TestClock clock = new TestClock();
  private final FeedPasses passes = passes("one");

  FeedPassesTest() {
    clock.set(NOW);
  }

  private FeedPasses passes(String pepper) {
    return new FeedPasses(
        new MockEnvironment().withProperty("MARK_PEPPER", pepper), clock.withZone(ZoneOffset.UTC));
  }

  @Test
  void holdsUntilItsExpiryAndNoLonger() {
    var issued = passes.issue();
    assertThat(issued.expiresAt()).isEqualTo("2026-12-24T03:00:00Z");
    assertThat(passes.valid(issued.pass())).isTrue();
    clock.set(issued.expiresAt().minusSeconds(1));
    assertThat(passes.valid(issued.pass())).isTrue();
    clock.set(issued.expiresAt());
    assertThat(passes.valid(issued.pass())).isFalse();
  }

  @Test
  void everyPhoneInTheSameHourHoldsTheSamePass() {
    String first = passes.issue().pass();
    clock.set(Instant.parse("2026-12-23T03:59:59Z"));
    assertThat(passes.issue().pass()).isEqualTo(first);
    clock.set(Instant.parse("2026-12-23T04:00:00Z"));
    assertThat(passes.issue().pass()).isNotEqualTo(first);
  }

  @Test
  void aLaterExpiryOrAnotherServersSignatureIsRefused() {
    byte[] raw = Base64.getUrlDecoder().decode(passes.issue().pass());
    for (int i = 0; i < raw.length; i++) {
      byte[] changed = raw.clone();
      changed[i] ^= 1;
      assertThat(passes.valid(Base64.getUrlEncoder().encodeToString(changed)))
          .as("byte " + i)
          .isFalse();
    }
    assertThat(passes.valid(passes("two").issue().pass())).isFalse();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "pass", "한글", "////", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
  void unreadablePassesAreRefused(String pass) {
    assertThat(passes.valid(pass)).isFalse();
  }

  @Test
  void anOpenGateOnlyCounts() {
    var gate = new FeedGate(passes, false);
    for (String pass : new String[] {passes.issue().pass(), null, "pass", "pass"}) {
      var request = new MockHttpServletRequest();
      if (pass != null) request.addHeader(FeedGate.PASS, pass);
      assertThat(gate.preHandle(request, new MockHttpServletResponse(), this)).isTrue();
    }
    assertThat(gate.count()).isEqualTo(new FeedAccess.Count(false, 1, 1, 2));
  }
}
