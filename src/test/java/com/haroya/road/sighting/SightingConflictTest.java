package com.haroya.road.sighting;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.haroya.road.common.ApiException;
import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.api.CurrentDevice;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

class SightingConflictTest {
  private static final String TYPE = "しなの鉄道/SR1系";
  private static final String DAILY = "sightings.sightings_daily_number";
  private final SightingRepository sightings = mock(SightingRepository.class);

  private Sighting.Item submit() throws IOException {
    var clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    var controller =
        new SightingController(sightings, mock(SightingPhotoStore.class), clock, new UploadLimit());
    var device = new CurrentDevice(UUID.randomUUID(), "reader", "mark");
    var data = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(8, 4, BufferedImage.TYPE_INT_RGB), "jpeg", data);
    var photo = new MockMultipartFile("photo", data.toByteArray());
    return controller.submit(device, new MockHttpServletResponse(), TYPE, photo, null);
  }

  private static DataIntegrityViolationException duplicate(String name) {
    var sql = new SQLException("duplicate", "23000", 1062);
    return new DataIntegrityViolationException(
        "duplicate", new ConstraintViolationException("duplicate", sql, name));
  }

  @Test
  void aDailyNumberRaceRetriesOnce() throws IOException {
    var saved = new Sighting.Item("1", TYPE, "approved", null, Instant.EPOCH, Instant.EPOCH);
    when(sightings.insert(any(), any())).thenThrow(duplicate(DAILY)).thenReturn(saved);
    assertThat(submit()).isSameAs(saved);
    verify(sightings, times(2)).insert(any(), any());
  }

  @Test
  void aSecondDailyNumberConflictPropagates() {
    var second = duplicate(DAILY);
    when(sightings.insert(any(), any())).thenThrow(duplicate(DAILY)).thenThrow(second);
    assertThatThrownBy(this::submit).isSameAs(second);
    verify(sightings, times(2)).insert(any(), any());
  }

  @Test
  void unrelatedDuplicateIsNotRetried() {
    var failure = duplicate("other.sightings_daily_number");
    when(sightings.insert(any(), any())).thenThrow(failure);
    assertThatThrownBy(this::submit).isSameAs(failure);
    verify(sightings).insert(any(), any());
  }

  @Test
  void aDuplicateTypeOnRetryIsStillAConflict() {
    when(sightings.insert(any(), any()))
        .thenThrow(duplicate(DAILY))
        .thenThrow(duplicate("sightings.sightings_device_type"));
    assertThatThrownBy(this::submit)
        .isInstanceOf(ApiException.class)
        .hasMessage("already_submitted");
    verify(sightings, times(2)).insert(any(), any());
  }
}
