package com.haroya.road.admin;

import com.haroya.road.riders.api.Recordings;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminRecordings {
  private final Recordings recordings;
  private final AdminAuthentication auth;
  private final AuditTrail audit;

  AdminRecordings(Recordings recordings, AdminAuthentication auth, AuditTrail audit) {
    this.recordings = recordings;
    this.auth = auth;
    this.audit = audit;
  }

  @Transactional
  void handle(AdminSession session, List<String> names) {
    auth.authorizeCase(session);
    int changed = recordings.handle(names);
    if (changed > 0)
      audit.persist("recordings/" + changed, "HANDLE", "RECORDING", "PENDING", "HANDLED");
  }

  @Transactional
  void reopen(AdminSession session, List<String> names) {
    auth.authorizeCase(session);
    int changed = recordings.reopen(names);
    if (changed > 0)
      audit.persist("recordings/" + changed, "REOPEN", "RECORDING", "HANDLED", "PENDING");
  }
}
