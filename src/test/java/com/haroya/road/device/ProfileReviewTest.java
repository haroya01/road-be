package com.haroya.road.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.api.ProfileReview.Profile;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class ProfileReviewTest {
  @Autowired ProfileReview review;
  @Autowired TransactionTemplate tx;
  @Autowired JdbcTemplate jdbc;
  private DeviceFixture fixture;
  private String mark;

  @BeforeEach
  void setup(@Autowired Devices devices) {
    fixture = new DeviceFixture(jdbc);
    var issued = devices.register(java.util.UUID.randomUUID(), "author");
    fixture.track(DeviceHashes.tokenHash(issued.token()));
    mark = issued.mark();
  }

  @AfterEach
  void cleanup() {
    fixture.close();
  }

  @Test
  void onlyExactMarksCanBeReviewedOrChanged() {
    for (String invalid :
        new String[] {null, "", mark.substring(1), " " + mark, mark + " ", "0000000000000000"}) {
      assertThat(review.inspect(invalid)).isEmpty();
      var locked = tx.execute(status -> review.lock(invalid));
      assertThat(locked).isEmpty();
      assertThatThrownBy(() -> tx.executeWithoutResult(status -> review.setHidden(invalid, true)))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(review.inspect(mark)).contains(new Profile(mark, "author", false));
  }

  @Test
  void lockAndChangeRequireTheCallersTransaction() {
    assertThatThrownBy(() -> review.lock(mark))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> review.setHidden(mark, true))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void changeRollsBackWithCallerAndReviewKeepsTheRealName() {
    var visible = new Profile(mark, "author", false);
    var hidden = new Profile(mark, "author", true);
    tx.executeWithoutResult(
        status -> {
          assertThat(review.lock(mark)).contains(visible);
          review.setHidden(mark, true);
          assertThat(review.inspect(mark)).contains(hidden);
          status.setRollbackOnly();
        });
    assertThat(review.inspect(mark)).contains(visible);
    tx.executeWithoutResult(status -> review.setHidden(mark, true));
    assertThat(review.inspect(mark)).contains(hidden);
    tx.executeWithoutResult(
        status -> {
          assertThat(review.lock(mark)).contains(hidden);
          review.setHidden(mark, false);
        });
    assertThat(review.inspect(mark)).contains(visible);
  }

  @Test
  void lockExcludesConcurrentWritersUntilCommit() {
    var other = new TransactionTemplate(tx.getTransactionManager());
    other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    String sql = "SELECT mark FROM devices WHERE mark = ? FOR UPDATE NOWAIT";
    tx.executeWithoutResult(
        status -> {
          assertThat(review.lock(mark)).isPresent();
          assertThatThrownBy(() -> other.execute(s -> jdbc.queryForObject(sql, String.class, mark)))
              .rootCause()
              .isInstanceOfSatisfying(
                  SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
        });
    String unlocked = other.execute(s -> jdbc.queryForObject(sql, String.class, mark));
    assertThat(unlocked).isEqualTo(mark);
  }
}
