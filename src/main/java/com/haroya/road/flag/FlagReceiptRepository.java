package com.haroya.road.flag;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface FlagReceiptRepository extends Repository<FlagReceipt, FlagReceipt.Key> {
  record State(boolean hidden, Long openedDay, Boolean reportedOpened) {}

  @Query("select count(r.flag)>0 from FlagReceipt r where r.viewer=:viewer and r.flag=:flag")
  boolean received(UUID viewer, long flag);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select r.hidden,r.openedDay,r.reportedOpened from FlagReceipt r where r.viewer=:viewer and r.flag=:flag")
  Optional<State> lock(UUID viewer, long flag);

  @Modifying
  @Query(
      "update FlagReceipt r set r.hidden=true,r.reportedOpened=:opened where r.viewer=:viewer and r.flag=:flag")
  void report(UUID viewer, long flag, boolean opened);

  @Modifying
  @Query("update FlagReceipt r set r.hidden=true where r.viewer=:viewer and r.flag=:flag")
  void hide(UUID viewer, long flag);
}
