package com.haroya.road.record;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.record.api.PublicRecords.Content;
import com.haroya.road.record.api.PublicRecords.Journey;
import com.haroya.road.record.api.PublicRecords.Summary;
import com.haroya.road.record.api.RecordWithdrawn;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
@Import(PublicRecordsTest.Receivers.class)
class PublicRecordsTest {
  private static final Instant NOW = Instant.parse("2026-12-01T18:00:00.123456Z");
  private static final String FERRY = "jr-miyajima|miyajimaguchi-pier|miyajima-pier";
  private static final Content PUBLISHED =
      new Content(
          List.of(FERRY),
          List.of("miyajima-pier"),
          List.of(new Journey("2026-12-02"), new Journey("2024-02-29")),
          NOW);

  @Autowired PublicRecords reads;
  @Autowired Records records;
  @Autowired TransactionTemplate tx;
  @Autowired QueryContracts contracts;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired Receivers receivers;
  private DeviceFixture devices;
  private UUID device;
  private TransactionTemplate other;

  @BeforeEach
  void setup(@LocalServerPort int port, @Autowired TestClock clock) throws Exception {
    clock.set(NOW);
    other = new TransactionTemplate(tx.getTransactionManager());
    other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    devices = new DeviceFixture(jdbc);
    var issued =
        RestClient.create("http://localhost:" + port)
            .post()
            .uri("/api/devices")
            .body(Map.of("nickname", UUID.randomUUID().toString().substring(0, 12)))
            .retrieve()
            .body(JsonNode.class);
    byte[] hash =
        MessageDigest.getInstance("SHA-256")
            .digest(issued.path("token").asString().getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    device = devices.idFor(hash);
  }

  @AfterEach
  void cleanup() {
    receivers.calls.clear();
    receivers.fail = false;
    if (device != null) {
      jdbc.update("DELETE FROM device_records WHERE device = UUID_TO_BIN(?)", device.toString());
    }
    devices.close();
  }

  private void publish() {
    records.replace(
        device,
        mapper.readTree(
            """
        {"ridden":["%s"],"visited":["miyajima-pier"],
         "journeys":[{"day":"2024-02-29","km":4},{"day":"2026-12-02"},{"day":"2024-02-29"}]}
        """
                .formatted(FERRY)));
  }

  @Test
  void registeredAndWithdrawnDevicesHaveNoPublicRecord() throws Exception {
    assertAbsent();
    publish();
    assertThat(contracts.capture("record-summary-present", () -> reads.summary(device)).value())
        .contains(new Summary(NOW));
    var content =
        contracts
            .capture("record-content-present", () -> reads.content(device))
            .value()
            .orElseThrow();
    assertThat(content).isEqualTo(PUBLISHED);
    assertThatThrownBy(() -> content.journeys().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(
            contracts
                .capture(
                    "record-lock-present", () -> tx.execute(status -> reads.lockForWrite(device)))
                .value())
        .isTrue();
    records.withdraw(device);
    assertAbsent();
  }

  private void assertAbsent() throws Exception {
    assertThat(contracts.capture("record-summary-absent", () -> reads.summary(device)).value())
        .isEmpty();
    assertThat(contracts.capture("record-content-absent", () -> reads.content(device)).value())
        .isEmpty();
    assertThat(
            contracts
                .capture(
                    "record-lock-absent", () -> tx.execute(status -> reads.lockForWrite(device)))
                .value())
        .isFalse();
  }

  @Test
  void emptySnapshotIsPublic() {
    records.replace(
        device,
        mapper.readTree(
            """
        {"ridden":[],"visited":[]}
        """));
    assertThat(reads.content(device)).contains(new Content(List.of(), List.of(), List.of(), NOW));
    assertThat(reads.summary(device)).contains(new Summary(NOW));
  }

  @Test
  void readsShareTheCallerSnapshotButLockChecksCurrentVisibility() {
    publish();
    tx.executeWithoutResult(
        status -> {
          assertThat(reads.summary(device)).contains(new Summary(NOW));
          other.executeWithoutResult(inner -> records.withdraw(device));
          assertThat(reads.content(device)).contains(PUBLISHED);
          assertThat(reads.lockForWrite(device)).isFalse();
        });
    assertThat(reads.content(device)).isEmpty();
  }

  @Test
  void lockRequiresCallerTransaction() throws Exception {
    contracts.capture(
        "record-lock-no-transaction",
        () ->
            assertThatThrownBy(() -> reads.lockForWrite(device))
                .isInstanceOf(IllegalTransactionStateException.class));
  }

  @Test
  void holdsRowUntilCallerCommits() {
    publish();
    tx.executeWithoutResult(
        status -> {
          assertThat(reads.lockForWrite(device)).isTrue();
          assertThatThrownBy(this::lockFromOtherConnection)
              .rootCause()
              .isInstanceOfSatisfying(
                  SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
        });
    lockFromOtherConnection();
  }

  private void lockFromOtherConnection() {
    other.executeWithoutResult(
        status ->
            assertThat(
                    jdbc.queryForObject(
                        "SELECT revision FROM device_records WHERE device = UUID_TO_BIN(?) FOR UPDATE NOWAIT",
                        Long.class,
                        device.toString()))
                .isZero());
  }

  @Test
  void notifiesInOrderAfterActualDeletionOnly() {
    publish();
    records.withdraw(device);
    records.withdraw(device);
    assertThat(receivers.calls).containsExactly("first:" + device, "second:" + device);
  }

  @Test
  void receiverFailureRollsBackWithdrawal() {
    publish();
    receivers.fail = true;
    assertThatThrownBy(() -> records.withdraw(device))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("receiver failed");
    assertThat(receivers.calls).containsExactly("first:" + device, "second:" + device);
    assertThat(reads.content(device)).contains(PUBLISHED);
  }

  static class Receivers {
    private final List<String> calls = new ArrayList<>();
    private final PublicRecords reads;
    private boolean fail;

    Receivers(PublicRecords reads) {
      this.reads = reads;
    }

    @EventListener
    @Order(1)
    void first(RecordWithdrawn event) {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
      assertThat(reads.summary(event.device())).isEmpty();
      calls.add("first:" + event.device());
    }

    @EventListener
    @Order(2)
    void second(RecordWithdrawn event) {
      calls.add("second:" + event.device());
      if (fail) throw new IllegalStateException("receiver failed");
    }
  }
}
