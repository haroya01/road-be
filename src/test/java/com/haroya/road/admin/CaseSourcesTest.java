package com.haroya.road.admin;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.haroya.road.community.api.PostReview;
import com.haroya.road.device.api.AppleStatus;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.flag.api.FlagReview;
import com.haroya.road.legacy.api.NoteReview;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.note.api.CardReview;
import com.haroya.road.odpt.api.OdptStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ui.ExtendedModelMap;

class CaseSourcesTest {
  private final ProfileReview profiles = mock(ProfileReview.class);
  private final PostReview posts = mock(PostReview.class);
  private final FlagReview flags = mock(FlagReview.class);
  private final CardReview cards = mock(CardReview.class);
  private final NoteReview notes = mock(NoteReview.class);
  private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
  private final CaseSources sources = new CaseSources(profiles, posts, flags, cards, notes, clock);
  private final UUID author = UUID.randomUUID();
  private final byte[] photo = {1, 2};

  private record Target(String label, String id, String content, int photos) {}

  private Target target(Kind kind) {
    return switch (kind) {
      case PROFILE -> {
        var profile = Optional.of(new ProfileReview.Profile("mark", "별명", false));
        when(profiles.inspect("mark")).thenReturn(profile);
        when(profiles.lock("mark"))
            .thenReturn(Optional.of(new ProfileReview.Profile("mark", "별명", true)));
        yield new Target("프로필", "mark", "별명", 0);
      }
      case COMMUNITY -> {
        var post = Optional.of(new PostReview.Detail("본문", "visible", false, Instant.MAX, false));
        when(posts.inspect(7)).thenReturn(post);
        when(posts.lock(7))
            .thenReturn(
                Optional.of(new PostReview.Detail("본문", "visible", false, Instant.MAX, true)));
        when(posts.author(7)).thenReturn(Optional.of(author));
        yield new Target("노선 글", "7", "본문", 0);
      }
      case FLAG -> {
        when(flags.inspect(7))
            .thenReturn(Optional.of(new FlagReview.Detail("약속", "오늘", true, false)));
        when(flags.lock(7)).thenReturn(Optional.of(true));
        when(flags.author(7)).thenReturn(Optional.of(author));
        when(flags.photo(7)).thenReturn(Optional.of(photo));
        yield new Target("사람 깃발", "7", "약속\n오늘", 1);
      }
      case CARD -> {
        when(cards.inspect(7))
            .thenReturn(Optional.of(new CardReview.Detail("여행", "인사", false, true, 1)));
        when(cards.lock(7)).thenReturn(Optional.of(true));
        when(cards.author(7)).thenReturn(Optional.of(author));
        when(cards.photo(7, 0)).thenReturn(Optional.of(photo));
        when(cards.photo(7, 1)).thenReturn(Optional.of(photo));
        yield new Target("카드", "7", "여행\n인사", 2);
      }
      case NOTE -> {
        var note = Optional.of(new NoteReview.Detail("답글", true, false));
        when(notes.inspect(7)).thenReturn(note);
        when(notes.lock(7)).thenReturn(Optional.of(new NoteReview.Detail("답글", true, true)));
        when(notes.author(7)).thenReturn(Optional.of(author));
        yield new Target("역 글", "7", "답글", 0);
      }
    };
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void everyKindHasALabelAndReviewSource(Kind kind) {
    var target = target(kind);
    var model = new ExtendedModelMap();
    var controller =
        new CaseController(
            mock(CaseQuery.class),
            mock(AdminCases.class),
            clock,
            mock(AppleStatus.class),
            mock(OdptStatus.class));
    controller.labels(model);
    assertThat(((Map<?, ?>) model.get("kinds")).get(kind)).isEqualTo(target.label());

    var source = sources.read(kind, target.id(), false);
    assertThat(source.content()).isEqualTo(target.content());
    assertThat(source.hidden()).isFalse();
    assertThat(source.photos()).isEqualTo(target.photos());
    assertThat(sources.author(kind, target.id()))
        .isEqualTo(kind == Kind.PROFILE ? Optional.empty() : Optional.of(author));
    for (int i = 0; i < target.photos(); i++)
      assertThat(sources.photo(kind, target.id(), i)).containsExactly(photo);
    assertThatThrownBy(() -> sources.photo(kind, target.id(), target.photos()))
        .isInstanceOf(AdminCases.Missing.class);
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void lockingAndVisibilityChangesUseTheReportedTarget(Kind kind) {
    var target = target(kind);
    assertThat(sources.read(kind, target.id(), true).hidden()).isTrue();
    for (boolean hidden : new boolean[] {true, false}) {
      sources.setHidden(kind, target.id(), hidden);
      switch (kind) {
        case PROFILE -> verify(profiles).setHidden("mark", hidden);
        case COMMUNITY -> verify(posts).setHidden(7, hidden);
        case FLAG -> verify(flags).setHidden(7, hidden);
        case CARD -> verify(cards).setHidden(7, hidden);
        case NOTE -> verify(notes).setHidden(7, hidden);
      }
    }
  }
}
