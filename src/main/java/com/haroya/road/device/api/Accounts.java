package com.haroya.road.device.api;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Accounts {
  enum Reason {
    SPAM,
    ABUSE,
    PERSONAL,
    OTHER
  }

  record Account(
      UUID id,
      String nickname,
      String mark,
      LocalDateTime joinedAt,
      boolean hidden,
      Reason reason,
      LocalDateTime suspendedAt) {
    public boolean suspended() {
      return suspendedAt != null;
    }
  }

  record Day(LocalDate date, long count) {}

  Optional<Account> find(UUID id);

  Optional<Account> named(String nickname);

  Optional<Account> marked(String mark);

  List<Account> suspended();

  List<Account> recent();

  boolean suspend(UUID id, Reason reason);

  boolean lift(UUID id);

  List<Day> signups(int days);
}
