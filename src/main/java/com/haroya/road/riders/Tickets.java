package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.find.api.AppProof;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateCrtKey;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Tickets {
  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  static final int PER_REQUEST = 60;
  static final int PER_DAY = 200;
  private static final int MESSAGE_BYTES = 32;
  private final EntityManager em;
  private final Clock clock;
  private final AppProof proof;
  private final SigningKeys keys;

  Tickets(EntityManager em, Clock clock, AppProof proof, SigningKeys keys) {
    this.em = em;
    this.clock = clock;
    this.proof = proof;
    this.keys = keys;
  }

  @Transactional
  RSAPrivateCrtKey approve(AppProof.Request request, String keyId, List<byte[]> blinded) {
    var today = today();
    var signing = keys.signing(today);
    if (signing == null || !signing.id().equals(keyId)) throw ApiException.conflict("observed_key");
    var key = BlindRsa.privateKey(signing.privateKey());
    if (!blinded.stream().allMatch(b -> BlindRsa.signable(b, key.getModulus()))) throw malformed();
    var proven = proof.check(request);
    if (proven.payload().size() != 2
        || !digest(keyId, blinded).equals(proven.payload().path("digest").stringValue("")))
      throw malformed();
    grant(proven.keyHash(), today, blinded.size());
    return key;
  }

  private void grant(byte[] keyHash, LocalDate today, int count) {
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
  }

  @Transactional
  void spendOnce(String ticket) {
    spend(ticket);
  }

  void spend(String ticket) {
    var parts = ticket == null ? new String[0] : ticket.split("\\.", -1);
    if (parts.length != 3) throw refused();
    byte[] message = decode(parts[0], MESSAGE_BYTES);
    byte[] signature = decode(parts[1], BlindRsa.BYTES);
    var key = keys.accepting(parts[2], today());
    if (key == null || !BlindRsa.verify(BlindRsa.publicKey(key.spki()), message, signature))
      throw refused();
    try {
      em.createQuery("insert into ObservedSpent (id.keyId, id.messageHash) values (:key, :hash)")
          .setParameter("key", key.id())
          .setParameter("hash", sha256().digest(message))
          .executeUpdate();
    } catch (ConstraintViolationException e) {
      throw refused();
    }
  }

  @Transactional
  void forget() {
    var today = today();
    em.createQuery(
            """
        delete from ObservedSpent s
        where s.id.keyId in (select k.id from ObservedKey k where k.signsFrom < :oldest)
        """)
        .setParameter("oldest", SigningKeys.oldest(today))
        .executeUpdate();
    em.createQuery("delete from ObservedGrant g where g.grantedOn < :day")
        .setParameter("day", today)
        .executeUpdate();
  }

  LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), TOKYO);
  }

  static ApiException malformed() {
    return ApiException.badRequest("observed_request");
  }

  private static ApiException refused() {
    return new ApiException(HttpStatus.FORBIDDEN, "observed_ticket");
  }

  private static byte[] decode(String value, int bytes) {
    var encoder = Base64.getUrlEncoder().withoutPadding();
    try {
      byte[] decoded = Base64.getUrlDecoder().decode(value);
      if (decoded.length == bytes && encoder.encodeToString(decoded).equals(value)) return decoded;
    } catch (IllegalArgumentException e) {
      throw refused();
    }
    throw refused();
  }

  private static String digest(String keyId, List<byte[]> blinded) {
    var digest = sha256();
    digest.update(keyId.getBytes(StandardCharsets.UTF_8));
    digest.update((byte) 0);
    blinded.forEach(digest::update);
    return Base64.getEncoder().encodeToString(digest.digest());
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
