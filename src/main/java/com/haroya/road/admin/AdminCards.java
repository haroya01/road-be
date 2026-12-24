package com.haroya.road.admin;

import com.haroya.road.catalog.api.CardCatalog;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminCards {
  private final CardCatalog catalog;
  private final AdminAuthentication auth;
  private final AuditTrail audit;
  private final TransactionTemplate transaction;

  AdminCards(
      CardCatalog catalog,
      AdminAuthentication auth,
      AuditTrail audit,
      TransactionTemplate transaction) {
    this.catalog = catalog;
    this.auth = auth;
    this.audit = audit;
    this.transaction = transaction;
  }

  void load(AdminSession session, InputStream bundle) throws IOException {
    transaction.executeWithoutResult(status -> auth.authorizeCase(session));
    int loaded = catalog.load(bundle).size();
    audit.persist("cards/" + loaded, "CARD_LOAD", "CARD", "NONE", "DRAFT");
  }

  @Transactional
  void publish(AdminSession session, List<String> codes) {
    auth.authorizeCase(session);
    int changed = catalog.publish(codes);
    if (changed > 0) audit.persist("cards/" + changed, "CARD_OPEN", "CARD", "DRAFT", "OPEN");
  }

  @Transactional
  void withdraw(AdminSession session, List<String> codes) {
    auth.authorizeCase(session);
    int changed = catalog.withdraw(codes);
    if (changed > 0) audit.persist("cards/" + changed, "CARD_CLOSE", "CARD", "OPEN", "DRAFT");
  }

  @Transactional
  void discard(AdminSession session, List<String> codes) {
    auth.authorizeCase(session);
    int changed = catalog.discard(codes);
    if (changed > 0) audit.persist("cards/" + changed, "CARD_DISCARD", "CARD", "DRAFT", "NONE");
  }
}
