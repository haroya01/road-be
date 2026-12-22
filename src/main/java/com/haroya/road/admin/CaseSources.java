package com.haroya.road.admin;

import com.haroya.road.community.api.PostReview;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.flag.api.FlagReview;
import com.haroya.road.legacy.api.NoteReview;
import com.haroya.road.moderation.api.CaseQuery.Summary;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.note.api.CardReview;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class CaseSources {
  enum Availability {
    AVAILABLE,
    GONE
  }

  record Source(
      String scope, String content, int photos, boolean hidden, Availability availability) {
    boolean gone() {
      return availability == Availability.GONE;
    }

    AdminSession.Review review(Summary item) {
      return new AdminSession.Review(
          item.number(), item.version(), item.kind() == Kind.PROFILE ? content : null);
    }
  }

  private final ProfileReview profiles;
  private final PostReview posts;
  private final FlagReview flags;
  private final CardReview cards;
  private final NoteReview notes;
  private final Clock clock;

  CaseSources(
      ProfileReview profiles,
      PostReview posts,
      FlagReview flags,
      CardReview cards,
      NoteReview notes,
      Clock clock) {
    this.profiles = profiles;
    this.posts = posts;
    this.flags = flags;
    this.cards = cards;
    this.notes = notes;
    this.clock = clock;
  }

  Source read(Kind kind, String target, boolean lock) {
    Optional<Source> source =
        switch (kind) {
          case PROFILE ->
              (lock ? profiles.lock(target) : profiles.inspect(target))
                  .map(
                      p ->
                          new Source(
                              "공개 프로필과 작성자 이름",
                              p.nickname(),
                              0,
                              p.moderationHidden(),
                              Availability.AVAILABLE));
          case COMMUNITY ->
              (lock ? posts.lock(id(target)) : posts.inspect(id(target)))
                  .map(
                      p -> {
                        if (!clock.instant().isBefore(p.expiresAt()))
                          return new Source("공개 종료", null, 0, p.hidden(), Availability.GONE);
                        return new Source(
                            p.reply() ? "노선 답글 · 부모 글의 공개 조건 적용" : "노선 글과 답글",
                            p.body(),
                            0,
                            p.hidden(),
                            Availability.AVAILABLE);
                      });
          case FLAG ->
              lock
                  ? flags.lock(id(target)).map(h -> flag(null, false, h))
                  : flags
                      .inspect(id(target))
                      .map(f -> flag(content(f.title(), f.body()), f.hasPhoto(), f.hidden()));
          case CARD ->
              lock
                  ? cards.lock(id(target)).map(h -> card(null, 0, h))
                  : cards
                      .inspect(id(target))
                      .map(
                          c ->
                              card(
                                  content(c.setLabel(), c.message()),
                                  1 + (c.showPhotos() ? c.backPhotoCount() : 0),
                                  c.moderationHidden()));
          case NOTE -> (lock ? notes.lock(id(target)) : notes.inspect(id(target))).map(this::note);
        };
    return source.orElseGet(() -> new Source("대상 없음", null, 0, false, Availability.GONE));
  }

  private String content(String title, String body) {
    return body == null ? title : title + "\n" + body;
  }

  private Source flag(String content, boolean photo, boolean hidden) {
    return new Source(
        "사람 깃발과 사진 · 개인 숨김 유지", content, photo ? 1 : 0, hidden, Availability.AVAILABLE);
  }

  private Source card(String content, int photos, boolean hidden) {
    return new Source(
        hidden ? "카드 · 숨김" : "카드 · 공개", content, photos, hidden, Availability.AVAILABLE);
  }

  private Source note(NoteReview.Detail detail) {
    String scope = (detail.reply() ? "답글" : "원글") + (detail.hidden() ? " · 숨김" : " · 공개");
    return new Source(scope, detail.body(), 0, detail.hidden(), Availability.AVAILABLE);
  }

  Optional<UUID> author(Kind kind, String target) {
    return switch (kind) {
      case PROFILE -> Optional.empty();
      case COMMUNITY -> posts.author(id(target));
      case FLAG -> flags.author(id(target));
      case CARD -> cards.author(id(target));
      case NOTE -> notes.author(id(target));
    };
  }

  void setHidden(Kind kind, String target, boolean hidden) {
    switch (kind) {
      case PROFILE -> profiles.setHidden(target, hidden);
      case COMMUNITY -> posts.setHidden(id(target), hidden);
      case FLAG -> flags.setHidden(id(target), hidden);
      case CARD -> cards.setHidden(id(target), hidden);
      case NOTE -> notes.setHidden(id(target), hidden);
    }
  }

  byte[] photo(Kind kind, String target, int position) {
    if (kind == Kind.FLAG && position == 0)
      return flags.photo(id(target)).orElseThrow(AdminCases.Missing::new);
    if (kind == Kind.CARD)
      return cards.photo(id(target), position).orElseThrow(AdminCases.Missing::new);
    throw new AdminCases.Missing();
  }

  private long id(String target) {
    try {
      long id = Long.parseLong(target);
      if (id > 0 && Long.toString(id).equals(target)) return id;
    } catch (NumberFormatException e) {
      throw new AdminCases.Missing();
    }
    throw new AdminCases.Missing();
  }
}
