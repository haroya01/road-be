package com.haroya.road.find;

import static com.haroya.road.find.AttestInput.ASSERTION;

import com.haroya.road.find.api.AppProof;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class KeyedAppProof implements AppProof {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();
  private final EntityManager em;
  private final Challenges challenges;
  private final AttestationVerifier verifier;

  KeyedAppProof(EntityManager em, Challenges challenges, AttestationVerifier verifier) {
    this.em = em;
    this.challenges = challenges;
    this.verifier = verifier;
  }

  @Override
  @Transactional
  public Proven check(Request request) {
    byte[] id = ASSERTION.decode(request.keyId(), 32, 32);
    byte[] payload = ASSERTION.decode(request.payload(), 1, 4096);
    byte[] assertion = ASSERTION.decode(request.assertion(), 1, 4096);
    JsonNode body;
    try {
      body = JSON.readTree(payload);
    } catch (JacksonException e) {
      throw ASSERTION.invalid();
    }
    byte[] challenge = ASSERTION.decode(body.path("challenge").stringValue(""), 32, 32);
    var key = em.find(AttestKey.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (key == null || !challenges.consume(challenge)) throw ASSERTION.invalid();
    key.verify(verifier, challenge, payload, assertion);
    return new Proven(AttestChallenge.digest(id), body);
  }
}
