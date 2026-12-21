package com.haroya.road.admin;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;

@Entity
@Table(name = "admin_operator")
class Operator implements PublicKeyCredentialUserEntityRepository {
  static final String NAME = "operator";
  @Id private int id;

  @jakarta.persistence.Column(updatable = false)
  private byte[] handle;

  long generation;
  String state;
  Instant leaseUntil;

  void begin(String purpose, Instant now) {
    if (purpose.equals("INITIAL")) {
      require(state.equals("NEW") || (state.equals("INITIAL") && !now.isBefore(leaseUntil)));
    } else {
      require(purpose.equals("RECOVER") && (active() || state.equals("RECOVER")));
    }
    generation++;
    state = purpose;
    leaseUntil = now.plusSeconds(300);
  }

  boolean active() {
    return state.equals("ACTIVE");
  }

  void check(long expected, boolean internal, Instant now) {
    require(
        generation == expected
            && (internal ? leaseUntil != null && now.isBefore(leaseUntil) : active()));
  }

  void activate() {
    state = "ACTIVE";
    leaseUntil = null;
  }

  static void require(boolean condition) {
    if (!condition) throw new Denied();
  }

  static final class Denied extends RuntimeException {}

  @Override
  public PublicKeyCredentialUserEntity findById(Bytes userId) {
    return new Bytes(handle).equals(userId) ? findByUsername(NAME) : null;
  }

  @Override
  public PublicKeyCredentialUserEntity findByUsername(String name) {
    return NAME.equals(name)
        ? ImmutablePublicKeyCredentialUserEntity.builder()
            .id(new Bytes(handle))
            .name(NAME)
            .displayName(NAME)
            .build()
        : null;
  }

  @Override
  public void save(PublicKeyCredentialUserEntity user) {
    throw new UnsupportedOperationException();
  }

  @Override
  public void delete(Bytes userId) {
    throw new UnsupportedOperationException();
  }
}
