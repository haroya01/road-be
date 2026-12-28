package com.haroya.road.admin;

import static com.haroya.road.admin.AdminSession.Purpose.*;
import static com.haroya.road.admin.VirtualPasskey.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0"
    })
@Transactional
class AdminAuthenticationServiceTest {
  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
  @Autowired AdminAuthentication auth;
  @Autowired TestClock clock;
  @Autowired EntityManager em;

  @BeforeEach
  void start() {
    clock.set(START);
  }

  private ConsumedApproval approval(String purpose) {
    return new ConsumedApproval(UUID.randomUUID().toString(), purpose, clock.instant());
  }

  private AdminSession begin(String purpose) {
    return new AdminSession(true, auth.approve(approval(purpose)), clock.instant());
  }

  private byte[] answer(VirtualPasskey key, AdminSession.Challenge challenge, String origin)
      throws Exception {
    return key.answer(
            JSON.readTree(Passkeys.JSON.writeValueAsBytes(challenge.options())), origin, true)
        .getBytes(UTF_8);
  }

  private void register(AdminSession session, VirtualPasskey key) throws Exception {
    var creation = auth.options(session, REGISTER, null);
    auth.verify(session, creation, answer(key, creation, INTERNAL));
    em.flush();
    em.clear();
    session.pending = true;
  }

  private AdminSession activate(VirtualPasskey key) throws Exception {
    var session = begin("INITIAL");
    register(session, key);
    var confirm = auth.options(session, CONFIRM, null);
    auth.verify(session, confirm, answer(key, confirm, INTERNAL));
    return session;
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1024})
  void registrationRejectsCredentialIdOutsideStorageBounds(int length) throws Exception {
    var session = begin("INITIAL");
    var challenge = auth.options(session, REGISTER, null);
    var input = answer(new VirtualPasskey(new byte[length]), challenge, INTERNAL);
    assertThatThrownBy(() -> auth.verify(session, challenge, input))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void maximumCredentialIdWithNoTransportsCanBeConfirmed() throws Exception {
    var session = begin("INITIAL");
    var key = new VirtualPasskey(new byte[1023]);
    var challenge = auth.options(session, REGISTER, null);
    var input = JSON.readTree(answer(key, challenge, INTERNAL));
    ((ObjectNode) input.get("response")).putArray("transports");
    auth.verify(session, challenge, JSON.writeValueAsBytes(input));
    em.flush();
    em.clear();
    session.pending = true;
    var confirm = auth.options(session, CONFIRM, null);
    assertThat(auth.verify(session, confirm, answer(key, confirm, INTERNAL)).isAuthenticated())
        .isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"id", "type", "attestedId", "attestationObject", "crossOrigin", "topOrigin"})
  void registrationRejectsInconsistentCredentialAndFramedClientData(String field) throws Exception {
    var session = begin("INITIAL");
    var challenge = auth.options(session, REGISTER, null);
    var input = (ObjectNode) JSON.readTree(answer(new VirtualPasskey(), challenge, INTERNAL));
    var other = encode(new byte[32]);
    switch (field) {
      case "type" -> input.put("type", "unknown");
      case "id" -> input.put("id", other);
      case "attestedId" -> input.put("id", other).put("rawId", other);
      case "attestationObject" ->
          ((ObjectNode) input.get("response")).put(field, encode(new byte[] {(byte) 0xa1}));
      case "crossOrigin", "topOrigin" -> {
        var response = (ObjectNode) input.get("response");
        var client =
            (ObjectNode)
                JSON.readTree(
                    Base64.getUrlDecoder().decode(response.get("clientDataJSON").asString()));
        if (field.equals("crossOrigin")) client.put(field, true);
        else client.put(field, INTERNAL);
        response.put("clientDataJSON", encode(JSON.writeValueAsBytes(client)));
      }
    }
    var bytes = JSON.writeValueAsBytes(input);
    assertThatThrownBy(() -> auth.verify(session, challenge, bytes))
        .isInstanceOf(Operator.Denied.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"RECOVER", "UNKNOWN"})
  void newOperatorRejectsRecoveryAndUnknownApprovalPurposes(String purpose) {
    assertThatThrownBy(() -> begin(purpose)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void approvalVerifiedBeforeLockIsDeniedAtTheFiveMinuteBoundary() {
    var approval = approval("INITIAL");
    clock.set(START.plusSeconds(300));
    assertThatThrownBy(() -> auth.approve(approval)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void consumedRecoveryCannotBeReplayedAfterApprovalFileCleanupFails() throws Exception {
    activate(new VirtualPasskey());
    var recovery = approval("RECOVER");
    auth.approve(recovery);
    em.flush();
    em.clear();
    var directory = Files.createTempDirectory(Path.of("build"), "approval-");
    var blocked = Files.createDirectory(directory.resolve(recovery.id));
    var child = Files.createFile(blocked.resolve("child"));
    try {
      new SshApprovals(directory, clock.withZone(ZoneOffset.UTC)).discard(recovery);
      assertThat(blocked).exists();
      var replay = new ConsumedApproval(recovery.id, "RECOVER", START);
      assertThatThrownBy(() -> auth.approve(replay)).isInstanceOf(Operator.Denied.class);
    } finally {
      Files.deleteIfExists(child);
      Files.deleteIfExists(blocked);
      Files.deleteIfExists(directory);
    }
  }

  @Test
  void initialEnrollmentCannotRestartBeforeLeaseExpires() {
    begin("INITIAL");
    clock.set(START.plusSeconds(299));
    assertThatThrownBy(() -> begin("INITIAL")).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void expiredInitialEnrollmentCanRestartWithSameCredentialAndNewGeneration() throws Exception {
    var first = begin("INITIAL");
    var key = new VirtualPasskey();
    register(first, key);
    clock.set(START.plusSeconds(300));
    var retry = begin("INITIAL");
    assertThat(retry.generation).isEqualTo(first.generation + 1);
    register(retry, key);
    var confirm = auth.options(retry, CONFIRM, null);
    assertThat(auth.verify(retry, confirm, answer(key, confirm, INTERNAL)).isAuthenticated())
        .isTrue();
  }

  @Test
  void expiredEnrollmentCannotIssueMoreOptions() {
    var session = begin("INITIAL");
    clock.set(START.plusSeconds(300));
    assertThatThrownBy(() -> auth.options(session, REGISTER, null))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void activeOperatorCannotStartInitialEnrollmentAgain() throws Exception {
    activate(new VirtualPasskey());
    assertThatThrownBy(() -> begin("INITIAL")).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void activatedEnrollmentCannotBeReused() throws Exception {
    var session = activate(new VirtualPasskey());
    assertThatThrownBy(() -> auth.validate(session)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void loginIsDeniedIfTheActiveCredentialDisappearsBeforeVerification() throws Exception {
    var key = new VirtualPasskey();
    var enrollment = activate(key);
    var session = new AdminSession(false, 0, START);
    var challenge = auth.options(session, LOGIN, null);
    var input = answer(key, challenge, PUBLIC);
    em.flush();
    int removed =
        em.createQuery("delete from AdminCredential k where k.generation = :generation")
            .setParameter("generation", enrollment.generation)
            .executeUpdate();
    assertThat(removed).isOne();
    em.clear();
    auth.validate(new AdminSession(false, enrollment.generation, START));
    assertThatThrownBy(() -> auth.verify(session, challenge, input))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void recoveryCannotRegisterTheSuspendedCredentialAgain() throws Exception {
    var key = new VirtualPasskey();
    activate(key);
    var recovery = begin("RECOVER");
    var creation = auth.options(recovery, REGISTER, null);
    var input = answer(key, creation, INTERNAL);
    assertThatThrownBy(() -> auth.verify(recovery, creation, input))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void cannotConfirmBeforeRegistration() {
    var session = begin("INITIAL");
    assertThatThrownBy(() -> auth.options(session, CONFIRM, null))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void pendingConfirmationBlocksAnotherRegistration() throws Exception {
    var session = begin("INITIAL");
    register(session, new VirtualPasskey());
    assertThatThrownBy(() -> auth.options(session, REGISTER, null))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void enrollmentCannotRequestRestoreReauthentication() {
    var session = begin("INITIAL");
    assertThatThrownBy(() -> auth.options(session, REAUTH, null))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void loginCannotBeRepeatedInAuthenticatedSession() throws Exception {
    var enrollment = activate(new VirtualPasskey());
    var session = new AdminSession(false, enrollment.generation, START);
    assertThatThrownBy(() -> auth.options(session, LOGIN, null))
        .isInstanceOf(Operator.Denied.class);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 31})
  void verificationRechecksBothChallengeAndSessionExpiryAfterTakingChallenge(int issuedAt)
      throws Exception {
    var key = new VirtualPasskey();
    activate(key);
    var session = new AdminSession(false, 0, START);
    clock.set(START.plusSeconds(issuedAt));
    session.issue(auth.options(session, LOGIN, null));
    var challenge = session.take(LOGIN, clock.instant());
    var input = answer(key, challenge, PUBLIC);
    clock.set(START.plusSeconds(issuedAt == 0 ? 90 : 120));
    assertThatThrownBy(() -> auth.verify(session, challenge, input))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void enrollmentAuthenticationCannotRestoreAdminPrivileges() throws Exception {
    var key = new VirtualPasskey();
    var session = begin("INITIAL");
    register(session, key);
    var confirm = auth.options(session, CONFIRM, null);
    var enrollment = auth.verify(session, confirm, answer(key, confirm, INTERNAL));
    var sessions = new AdminSessions(clock.withZone(ZoneOffset.UTC));
    var request = new MockHttpServletRequest();
    var response = new MockHttpServletResponse();
    sessions.login(request, response, session.generation, enrollment);
    assertThatThrownBy(() -> sessions.restore(request)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void caseAccessRejectsTheInternalSessionEvenAfterPasskeyConfirmation() throws Exception {
    var enrollment = activate(new VirtualPasskey());
    assertThat(enrollment.valid(clock.instant())).isTrue();
    assertThatThrownBy(() -> auth.authorizeCase(enrollment)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void caseAccessExpiresAtExactlyTenIdleMinutes() throws Exception {
    var enrollment = activate(new VirtualPasskey());
    var session = new AdminSession(false, enrollment.generation, START);
    clock.set(START.plusSeconds(600).minusNanos(1));
    auth.authorizeCase(session);
    clock.set(START.plusSeconds(600));
    assertThatThrownBy(() -> auth.authorizeCase(session)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void recoveryRevokesCaseAccessForAnOtherwiseValidSession() throws Exception {
    var enrollment = activate(new VirtualPasskey());
    var session = new AdminSession(false, enrollment.generation, START);
    auth.authorizeCase(session);
    begin("RECOVER");
    assertThat(session.valid(clock.instant())).isTrue();
    assertThatThrownBy(() -> auth.authorizeCase(session)).isInstanceOf(Operator.Denied.class);
  }

  @Test
  void reauthenticationAuditsTheVerifiedCaseAtTheReasonLengthLimit() throws Exception {
    var key = new VirtualPasskey();
    var enrollment = activate(key);
    var session = new AdminSession(false, enrollment.generation, START);
    var target = new AdminSession.Target(UUID.randomUUID(), 0L, "RESTORE", "A".repeat(40));
    var challenge = auth.options(session, REAUTH, target);
    var result = auth.verify(session, challenge, answer(key, challenge, PUBLIC));
    assertThat(result.isAuthenticated()).isTrue();
    em.flush();
    em.clear();
    var audit =
        em.createQuery("select a from AdminAudit a where a.action = 'REAUTH'", AdminAudit.class)
            .getSingleResult();
    assertThat(audit.targetRef).isEqualTo(target.caseNumber().toString());
    assertThat(audit.outcome).isEqualTo("VERIFIED");
  }
}
