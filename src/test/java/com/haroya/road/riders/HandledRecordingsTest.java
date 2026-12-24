package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haroya.road.common.ApiException;
import com.haroya.road.riders.api.Recordings.Recording;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.storage.api.PhotoObjects.Stored;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

@IntegrationTest
class HandledRecordingsTest {
  private static final Instant NOW = Instant.parse("2026-12-24T07:00:00Z");
  @Autowired HandledRecordings handled;
  @Autowired ObservedCleanup cleanup;
  @Autowired TestClock clock;

  private static String name() {
    return "20261224-160000-" + UUID.randomUUID() + ".field";
  }

  @Test
  void aMarkOutlivesItsFileSoAnExpiringRecordingNeverComesBack() {
    String name = name();
    clock.set(NOW);
    assertThat(handled.add(List.of(name))).isOne();
    clock.set(NOW.plus(Duration.ofDays(39)));
    cleanup.run();
    assertThat(handled.times()).containsEntry(name, NOW);
    clock.set(NOW.plus(Duration.ofDays(41)));
    cleanup.run();
    assertThat(handled.times()).doesNotContainKey(name);
  }

  @Test
  void showsTheNewestTwoHundredAndCountsTheRest() {
    var objects = mock(PhotoObjects.class);
    var marks = mock(HandledRecordings.class);
    var stored =
        IntStream.range(0, 203)
            .mapToObj(i -> new Stored("recordings/" + name(), 10, NOW.minusSeconds(i)))
            .toList();
    String done = stored.getFirst().key().substring("recordings/".length());
    when(objects.list("recordings/")).thenReturn(stored);
    when(marks.times()).thenReturn(Map.of(done, NOW));
    var inbox = new StoredRecordings(objects, marks).inbox();
    assertThat(inbox.pending()).hasSize(200);
    assertThat(inbox.pending().getFirst().storedAt()).isEqualTo(NOW.minusSeconds(1));
    assertThat(inbox.more()).isEqualTo(2);
    assertThat(inbox.bytes()).isEqualTo(2000);
    assertThat(inbox.handled()).extracting(Recording::name).containsExactly(done);
  }

  @Test
  void aFailedFileLeavesTheArchiveVisiblyBroken() {
    var objects = mock(PhotoObjects.class);
    var first = new Recording(name(), 4, NOW, null);
    var second = new Recording(name(), 4, NOW, null);
    when(objects.open("recordings/" + first.name()))
        .thenReturn(new ByteArrayInputStream(new byte[4]));
    when(objects.open("recordings/" + second.name()))
        .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "photo_storage_unavailable"));
    var out = new ByteArrayOutputStream();
    var recordings = new StoredRecordings(objects, mock(HandledRecordings.class));
    assertThatThrownBy(() -> recordings.zip(List.of(first, second), out))
        .isInstanceOf(ApiException.class);
    assertThat(new String(out.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1))
        .doesNotContain("PK\u0005\u0006");
  }
}
