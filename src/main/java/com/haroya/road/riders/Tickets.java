package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import jakarta.persistence.EntityManager;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Tickets {
  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  static final int PER_REQUEST = 60;
  static final int PER_DAY = 200;
  static final int LIFE_DAYS = 8;
  private final SecureRandom random = new SecureRandom();
  private final EntityManager em;
  private final Clock clock;

  Tickets(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  record Issued(List<String> tickets, LocalDate expiresOn) {}

  @Transactional
  Issued issue(byte[] keyHash, int count) {
    var today = today();
    em.createQuery(
            """
        insert into ObservedGrant (keyHash, grantedOn, granted) values (:key, :day, :count)
        on conflict do update set granted = granted + excluded.granted
        """)
        .setParameter("key", keyHash)
        .setParameter("day", today)
        .setParameter("count", count)
        .executeUpdate();
    int granted =
        em.createQuery(
                "select g.granted from ObservedGrant g where g.keyHash = :key and g.grantedOn = :day",
                Integer.class)
            .setParameter("key", keyHash)
            .setParameter("day", today)
            .getSingleResult();
    if (granted > PER_DAY) throw ApiException.tooMany("observed_limit");
    var expires = today.plusDays(LIFE_DAYS);
    var tickets = new ArrayList<String>();
    for (int i = 0; i < count; i++) {
      byte[] ticket = new byte[32];
      random.nextBytes(ticket);
      em.persist(new ObservedTicket(hash(ticket), expires));
      tickets.add(Base64.getEncoder().encodeToString(ticket));
    }
    return new Issued(List.copyOf(tickets), expires);
  }

  void spend(String ticket) {
    byte[] raw;
    try {
      raw = Base64.getDecoder().decode(ticket == null ? "" : ticket);
    } catch (IllegalArgumentException e) {
      throw refused();
    }
    if (raw.length != 32
        || em.createQuery(
                    "delete from ObservedTicket t where t.ticketHash = :hash and t.expiresOn > :today")
                .setParameter("hash", hash(raw))
                .setParameter("today", today())
                .executeUpdate()
            != 1) throw refused();
  }

  LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), TOKYO);
  }

  private static ApiException refused() {
    return new ApiException(HttpStatus.FORBIDDEN, "observed_ticket");
  }

  private static byte[] hash(byte[] value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
