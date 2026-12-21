package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Devices {
  private static final Duration RENAME_COOLDOWN = Duration.ofHours(1);

  private final DeviceRepository repository;
  private final DeviceHashes hashes;
  private final Clock clock;

  Devices(DeviceRepository repository, DeviceHashes hashes, Clock clock) {
    this.repository = repository;
    this.hashes = hashes;
    this.clock = clock;
  }

  record Issued(UUID token, String nickname, String mark) {}

  record Updated(String nickname, String mark) {}

  @Transactional
  Issued register(String rawNickname) {
    Nickname name = new Nickname(rawNickname);
    UUID token = UUID.randomUUID();
    UUID id = UUID.randomUUID();
    String mark = hashes.mark(id);
    Device device = new Device(id, DeviceHashes.tokenHash(token), name, mark, now());
    try {
      repository.saveAndFlush(device);
    } catch (DataIntegrityViolationException e) {
      throw translateConflict(e);
    }
    return new Issued(token, name.value(), mark);
  }

  @Transactional
  Updated rename(CurrentDevice device, String rawNickname) {
    Nickname name = new Nickname(rawNickname);
    String key = name.key();
    LocalDateTime now = now();
    int changed;
    try {
      changed = repository.rename(device.id(), name.value(), key, now, now.minus(RENAME_COOLDOWN));
    } catch (DataIntegrityViolationException e) {
      throw translateConflict(e);
    }
    if (changed == 0) {
      if (repository.existsByNicknameKeyAndIdNot(key, device.id())) {
        throw ApiException.conflict("nickname_taken");
      }
      throw ApiException.tooMany("rename_cooldown").with("seconds", RENAME_COOLDOWN.toSeconds());
    }
    return new Updated(name.value(), device.mark());
  }

  private static RuntimeException translateConflict(DataIntegrityViolationException e) {
    if (e.getCause() instanceof ConstraintViolationException violation) {
      String constraint = violation.getConstraintName();
      if ("devices_nickname_key".equals(constraint)
          || "devices.devices_nickname_key".equals(constraint)) {
        return ApiException.conflict("nickname_taken");
      }
    }
    return e;
  }

  @Transactional(readOnly = true)
  CurrentDevice require(String header) {
    if (header == null || !header.startsWith("Bearer ")) {
      throw ApiException.unauthorized();
    }
    UUID token;
    try {
      token = UUID.fromString(header.substring(7).trim());
    } catch (IllegalArgumentException e) {
      throw ApiException.unauthorized();
    }
    return repository
        .findByTokenHash(DeviceHashes.tokenHash(token))
        .orElseThrow(ApiException::unauthorized);
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }
}
