package com.haroya.road.device;

import com.haroya.road.device.api.ProfileReview;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class DatabaseProfileReview implements ProfileReview {
  private static final Pattern MARK = Pattern.compile("[0-9a-f]{16}");
  private final DeviceRepository repository;

  DatabaseProfileReview(DeviceRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Profile> inspect(String mark) {
    return valid(mark) ? repository.findProfileByMark(mark) : Optional.empty();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Profile> lock(String mark) {
    return valid(mark) ? repository.findLockedProfileByMark(mark) : Optional.empty();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void setHidden(String mark, boolean hidden) {
    if (!valid(mark) || repository.setHidden(mark, hidden) != 1) {
      throw new IllegalArgumentException("Unknown profile");
    }
  }

  private static boolean valid(String mark) {
    return mark != null && MARK.matcher(mark).matches();
  }
}
