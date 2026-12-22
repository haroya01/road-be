package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.AppleErasure;
import com.haroya.road.device.api.CurrentDevice;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

@Repository
@Transactional(isolation = Isolation.READ_COMMITTED)
class AppleAccounts implements AppleErasure {
  private final AppleLimit signups = new AppleLimit(120);
  private final EntityManager em;
  private final Devices devices;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  AppleAccounts(EntityManager em, Devices devices, Clock clock, ApplicationEventPublisher events) {
    this.em = em;
    this.devices = devices;
    this.clock = clock;
    this.events = events;
  }

  record Pending(boolean nicknameRequired, UUID signupToken, int expiresIn) {}

  Object login(AppleVerifier.Grant grant) {
    var account = em.find(AppleIdentity.class, grant.subject, LockModeType.PESSIMISTIC_WRITE);
    if (account == null) {
      account = new AppleIdentity();
      account.subjectHash = grant.subject;
    } else if (account.authorizedAt > grant.authorizedAt) {
      throw ApiException.unauthorized();
    }
    account.authorizedAt = grant.authorizedAt;
    if (grant.ciphertext != null) account.ciphertext = grant.ciphertext;
    em.persist(grant.receipt);
    UUID token = UUID.randomUUID();
    if (account.device == null) {
      if (em.find(AppleBan.class, grant.subject) != null)
        throw new ApiException(HttpStatus.FORBIDDEN, "suspended");
      account.ticketHash = DeviceHashes.tokenHash(token);
      account.expiresAt = now() + 600;
      em.persist(account);
      return new Pending(true, token, 600);
    }
    var device = rotate(account.device, token);
    return new Devices.Issued(token, device.nickname(), device.mark());
  }

  Devices.Issued signup(String ticket, String nickname) {
    UUID token;
    try {
      if (ticket == null || ticket.length() != 36) throw ApiException.unauthorized();
      token = UUID.fromString(ticket);
    } catch (IllegalArgumentException invalid) {
      throw ApiException.unauthorized();
    }
    var account =
        em.createQuery("from AppleIdentity where ticketHash=:hash", AppleIdentity.class)
            .setParameter("hash", DeviceHashes.tokenHash(token))
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (account == null || account.expiresAt <= now()) throw ApiException.unauthorized();
    signups.check(clock.instant());
    UUID id = UUID.randomUUID();
    var issued = devices.register(id, nickname);
    account.device = id;
    account.ticketHash = null;
    account.expiresAt = null;
    return issued;
  }

  void change(AppleVerifier.Change change) {
    boolean deleted = change.type.equals("account-deleted") || change.type.equals("account-delete");
    if (!deleted && !change.type.equals("consent-revoked")) return;
    var account = em.find(AppleIdentity.class, change.subject, LockModeType.PESSIMISTIC_WRITE);
    if (account == null || change.time < account.authorizedAt) return;
    if (em.find(AppleReceipt.class, change.eventHash) != null) return;
    em.persist(new AppleReceipt(change.eventHash, now() + 86400));
    if (account.device == null) {
      em.remove(account);
      return;
    }
    if (deleted) events.publishEvent(new Requested(current(account.device)));
    else rotate(account.device, UUID.randomUUID());
  }

  private CurrentDevice rotate(UUID id, UUID token) {
    em.createQuery("update Device set tokenHash=:hash where id=:id")
        .setParameter("hash", DeviceHashes.tokenHash(token))
        .setParameter("id", id)
        .executeUpdate();
    return current(id);
  }

  private CurrentDevice current(UUID id) {
    return em.createQuery("select id,nickname,mark from Device where id=:id", CurrentDevice.class)
        .setParameter("id", id)
        .getSingleResult();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean enqueue(UUID device) {
    var account =
        em.createQuery("from AppleIdentity where device=:device", AppleIdentity.class)
            .setParameter("device", device)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (account == null || account.ciphertext == null) return false;
    em.persist(new AppleRevocation(account.ciphertext, now()));
    return true;
  }

  private long now() {
    return clock.instant().getEpochSecond();
  }
}
