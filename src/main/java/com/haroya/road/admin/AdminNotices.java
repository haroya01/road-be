package com.haroya.road.admin;

import com.haroya.road.push.api.Notices;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminNotices {
  private final Notices notices;
  private final AdminAuthentication auth;
  private final AuditTrail audit;
  private final Clock clock;
  private final TransactionTemplate transaction;

  AdminNotices(
      Notices notices,
      AdminAuthentication auth,
      AuditTrail audit,
      Clock clock,
      TransactionTemplate transaction) {
    this.notices = notices;
    this.auth = auth;
    this.audit = audit;
    this.clock = clock;
    this.transaction = transaction;
  }

  @Transactional
  UUID create(AdminSession session, String title, String body, String link) {
    auth.authorizeCase(session);
    var id = notices.create(title, body, link);
    audit.persist(id.toString(), "NOTICE_WRITE", "NOTICE", "NONE", "DRAFT");
    return id;
  }

  Notices.Delivery test(AdminSession session, UUID id, String nickname) {
    transaction.executeWithoutResult(status -> auth.authorizeCase(session));
    if (notices.find(id).isEmpty()) throw new AdminCases.Missing();
    var result = notices.test(id, nickname);
    audit.persist(id.toString(), "NOTICE_TEST", "NOTICE", "DRAFT", result.name());
    return result;
  }

  @Transactional
  void send(AdminSession session, UUID id) {
    auth.authorizeCase(session);
    if (notices.find(id).isEmpty()) throw new AdminCases.Missing();
    session.consume(new AdminSession.Target(id, 0L, "SEND", "NOTICE"), clock.instant());
    if (!notices.start(id)) throw new AdminCases.Conflict();
    audit.persist(id.toString(), "NOTICE_SEND", "NOTICE", "DRAFT", "SENDING");
  }
}
