package com.haroya.road.record;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.record.api.RecordWithdrawn;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class Records {
  private static final Duration COOLDOWN = Duration.ofSeconds(5);
  private final RecordRepository repository;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final ApplicationEventPublisher events;
  private final DeviceLifecycle lifecycle;

  Records(
      DeviceLifecycle lifecycle,
      RecordRepository repository,
      ObjectMapper mapper,
      Clock clock,
      ApplicationEventPublisher events) {
    this.lifecycle = lifecycle;
    this.repository = repository;
    this.mapper = mapper;
    this.clock = clock;
    this.events = events;
  }

  record Uploaded(Instant updatedAt, int ridden, int visited) {}

  @Transactional
  Uploaded replace(UUID device, JsonNode request) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    RecordSnapshot snapshot = RecordSnapshot.from(request, now);
    String ridden = mapper.writeValueAsString(snapshot.ridden());
    String visited = mapper.writeValueAsString(snapshot.visited());
    String journeys = mapper.writeValueAsString(snapshot.journeys());
    LocalDateTime updatedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
    lifecycle.requireActive(device);
    var revision = repository.revisionOf(device);
    if (revision.isEmpty()) {
      insert(new DeviceRecord(device, ridden, visited, journeys, updatedAt));
    } else if (repository.replace(
            device, revision.get(), ridden, visited, journeys, updatedAt, updatedAt.minus(COOLDOWN))
        == 0) {
      throw RecordError.COOLDOWN.exception();
    }
    return new Uploaded(now, snapshot.ridden().size(), snapshot.visited().size());
  }

  private void insert(DeviceRecord record) {
    try {
      repository.saveAndFlush(record);
    } catch (DataIntegrityViolationException e) {
      if (e.getCause() instanceof ConstraintViolationException violation) {
        String constraint = violation.getConstraintName();
        if ("PRIMARY".equals(constraint) || "device_records.PRIMARY".equals(constraint)) {
          throw RecordError.COOLDOWN.exception();
        }
      }
      throw e;
    }
  }

  @Transactional
  void withdraw(UUID device) {
    lifecycle.requireActive(device);
    if (repository.withdraw(device) == 1) {
      events.publishEvent(new RecordWithdrawn(device));
    }
  }
}
