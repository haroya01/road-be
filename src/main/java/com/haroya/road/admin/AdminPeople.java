package com.haroya.road.admin;

import com.haroya.road.device.api.Accounts;
import com.haroya.road.device.api.Accounts.Account;
import com.haroya.road.device.api.Accounts.Reason;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.riders.api.Surveyors;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminPeople {
  private final Accounts accounts;
  private final CaseQuery cases;
  private final CaseSources sources;
  private final AdminAuthentication auth;
  private final AuditTrail audit;
  private final Surveyors surveyors;
  private final Clock clock;

  AdminPeople(
      Accounts accounts,
      CaseQuery cases,
      CaseSources sources,
      AdminAuthentication auth,
      AuditTrail audit,
      Surveyors surveyors,
      Clock clock) {
    this.surveyors = surveyors;
    this.accounts = accounts;
    this.cases = cases;
    this.sources = sources;
    this.auth = auth;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  Account author(UUID number) {
    var target = cases.target(number).orElseThrow(AdminCases.Missing::new);
    var account =
        target.kind() == Kind.PROFILE
            ? accounts.marked(target.key())
            : sources.author(target.kind(), target.key()).flatMap(accounts::find);
    return account.orElseThrow(AdminCases.Missing::new);
  }

  @Transactional
  void change(AdminSession session, UUID id, boolean suspend, String reason) {
    auth.authorizeCase(session);
    if (accounts.find(id).isEmpty()) throw new AdminCases.Missing();
    String action = suspend ? "SUSPEND" : "LIFT";
    session.consume(new AdminSession.Target(id, 0L, action, reason), clock.instant());
    if (!(suspend ? accounts.suspend(id, Reason.valueOf(reason)) : accounts.lift(id)))
      throw new AdminCases.Conflict();
    audit.persist(
        id.toString(),
        action,
        reason,
        suspend ? "ACTIVE" : "SUSPENDED",
        suspend ? "SUSPENDED" : "ACTIVE");
  }

  boolean surveyor(UUID id) {
    return surveyors.contains(id);
  }

  @Transactional
  void survey(AdminSession session, UUID id, boolean appoint) {
    auth.authorizeCase(session);
    if (accounts.find(id).isEmpty()) throw new AdminCases.Missing();
    String action = appoint ? "APPOINT" : "DISMISS";
    session.consume(new AdminSession.Target(id, 0L, action, "SURVEY"), clock.instant());
    if (!(appoint ? surveyors.appoint(id) : surveyors.dismiss(id))) throw new AdminCases.Conflict();
    audit.persist(
        id.toString(),
        action,
        "SURVEY",
        appoint ? "RIDER" : "SURVEYOR",
        appoint ? "SURVEYOR" : "RIDER");
  }
}
