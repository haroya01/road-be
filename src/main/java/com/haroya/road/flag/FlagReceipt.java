package com.haroya.road.flag;

import com.haroya.road.flag.FlagHandout.Slot;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "flag_receipts")
@IdClass(FlagReceipt.Key.class)
public class FlagReceipt {
  record Key(UUID viewer, long flag) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID viewer;

  @Id private long flag;

  @Column(nullable = false)
  private long day;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  @Column(length = 2, nullable = false)
  private Slot slot;

  @Column(nullable = false)
  private long receivedAt;

  @Column(nullable = false)
  private long expiresDay;

  @Column private Long openedDay;

  @Column(nullable = false)
  private boolean hidden;

  @Column private Boolean reportedOpened;

  public static final String OPENED_REPORT =
      """
      (exists (select 1 from FlagReceipt r where r.flag=f.id
                and r.reportedOpened=true and r.openedDay is not null)
       or exists (select 1 from FlagHide h where h.flag=f.id and h.reported=true))
      """;

  protected FlagReceipt() {}
}
