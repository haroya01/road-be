package com.haroya.road.flag;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface FlagReceiptRepository extends Repository<FlagReceipt, FlagReceipt.Key> {
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r.hidden from FlagReceipt r where r.viewer=:viewer and r.flag=:flag")
  Optional<Boolean> lockHidden(UUID viewer, long flag);

  @Modifying
  @Query("update FlagReceipt r set r.hidden=true where r.viewer=:viewer and r.flag=:flag")
  void hide(UUID viewer, long flag);
}
