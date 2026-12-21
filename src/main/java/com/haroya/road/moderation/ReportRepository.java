package com.haroya.road.moderation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface ReportRepository extends JpaRepository<Report, Long> {
  boolean existsByReporterAndKindAndTarget(UUID reporter, String kind, String target);

  @Query("select r.target from Report r where r.reporter = :reporter and r.kind = :kind")
  List<String> targets(UUID reporter, String kind);

  long countByKindAndTarget(String kind, String target);
}
