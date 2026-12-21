package com.haroya.road.moderation;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ReportRepository extends JpaRepository<Report, Long> {
  boolean existsByReporterAndKindAndTarget(UUID reporter, String kind, String target);
}
