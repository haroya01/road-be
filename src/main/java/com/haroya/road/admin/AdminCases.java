package com.haroya.road.admin;

import static com.haroya.road.moderation.api.CaseActions.Decision.*;

import com.haroya.road.admin.CaseSources.Source;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseActions.Decision;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.CaseQuery.*;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminCases {
  static final class Missing extends RuntimeException {}

  static final class Conflict extends RuntimeException {}

  enum Reason {
    SPAM,
    ABUSE,
    PERSONAL,
    SAFE,
    INSUFFICIENT,
    GONE
  }

  record Command(UUID operation, long version, Decision action, Reason reason) {
    Command {
      if (version < 1
          || !switch (action) {
            case HIDE ->
                reason == Reason.SPAM || reason == Reason.ABUSE || reason == Reason.PERSONAL;
            case DISMISS, RESTORE -> reason == Reason.SAFE || reason == Reason.INSUFFICIENT;
            case CLOSE -> reason == Reason.GONE;
          }) throw new IllegalArgumentException();
    }

    boolean matches(AdminAudit row, UUID number) {
      return row.operatorId == 1
          && row.targetRef.equals(number.toString())
          && row.action.equals(action.name())
          && row.reason.equals(reason.name())
          && row.previousResult.endsWith("/" + version);
    }
  }

  record Detail(Summary item, Source source, long round, History history) {
    boolean allowed(Decision action) {
      return AdminCases.allowed(item, source, action);
    }
  }

  private static boolean allowed(Summary item, Source source, Decision action) {
    if (!source.supported()) return false;
    if (source.gone()) return action == CLOSE && item.pending() > 0;
    boolean hidden = item.hiddenBy() != HiddenBy.NONE;
    if (source.hidden() != hidden) return false;
    return switch (action) {
      case HIDE -> item.pending() > 0;
      case DISMISS -> !hidden && item.pending() > 0;
      case RESTORE -> hidden;
      case CLOSE -> false;
    };
  }

  private final AdminAuthentication auth;
  private final CaseQuery cases;
  private final CaseActions actions;
  private final CaseSources sources;
  private final EntityManager em;
  private final AuditTrail audit;
  private final Clock clock;

  AdminCases(
      AdminAuthentication auth,
      CaseQuery cases,
      CaseActions actions,
      CaseSources sources,
      EntityManager em,
      AuditTrail audit,
      Clock clock) {
    this.auth = auth;
    this.cases = cases;
    this.actions = actions;
    this.sources = sources;
    this.em = em;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  Detail detail(UUID number, Long round, long after) {
    var item = cases.detail(number, round).orElseThrow(Missing::new);
    long latest = item.latestRound();
    long selected = round == null ? latest : round;
    if (selected < 1 || selected > latest || after < 0) throw new Missing();
    var source = sources.read(item.kind(), item.target(), false);
    return new Detail(item, source, selected, cases.history(number, selected, after));
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void decide(AdminSession session, UUID number, Command cmd) {
    auth.authorizeCase(session);
    var previous = em.find(AdminAudit.class, cmd.operation.toString());
    if (previous != null) {
      if (!cmd.matches(previous, number)) throw new Conflict();
      return;
    }
    var target = cases.target(number).orElseThrow(Missing::new);
    var source = sources.read(target.kind(), target.key(), true);
    var item = locked(number, cmd.version, target);
    if (!session.matches(cmd.operation, source.review(item)) || !allowed(item, source, cmd.action))
      throw new Conflict();
    if (cmd.action == RESTORE)
      session.consume(
          new AdminSession.Target(number, cmd.version, cmd.action.name(), cmd.reason.name()),
          clock.instant());
    var result = actions.decide(number, cmd.version, cmd.action);
    if (cmd.action == RESTORE || (cmd.action == HIDE && !source.hidden()))
      sources.setHidden(item.kind(), item.target(), cmd.action == HIDE);
    audit.persist(
        cmd.operation,
        number.toString(),
        cmd.action.name(),
        cmd.reason.name(),
        state(item),
        state(result));
  }

  private Summary locked(UUID number, long version, Target target) {
    var item = actions.lock(number).orElseThrow(Missing::new);
    if (item.version() != version
        || item.kind() != target.kind()
        || !item.target().equals(target.key())) throw new Conflict();
    return item;
  }

  private String state(Summary item) {
    return (item.pending() > 0 ? "PENDING/" : "CLOSED/")
        + item.hiddenBy().name()
        + "/"
        + item.version();
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  byte[] photo(AdminSession session, UUID number, long version) {
    auth.authorizeCase(session);
    var target = cases.target(number).filter(t -> t.kind() == Kind.FLAG).orElseThrow(Missing::new);
    var source = sources.read(target.kind(), target.key(), true);
    if (source.gone()) throw new Missing();
    var item = locked(number, version, target);
    var image = sources.photo(item.target());
    audit.persist(number.toString(), "VIEW_PHOTO", "EVIDENCE", state(item), "VIEWED");
    return image;
  }
}
