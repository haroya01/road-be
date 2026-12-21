package com.haroya.road.record;

import com.haroya.road.record.api.PublicRecords;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional(readOnly = true)
class DatabasePublicRecords implements PublicRecords {
  private final RecordRepository repository;
  private final ObjectMapper mapper;

  DatabasePublicRecords(RecordRepository repository, ObjectMapper mapper) {
    this.repository = repository;
    this.mapper = mapper;
  }

  @Override
  public Optional<Summary> summary(UUID device) {
    return repository.updatedAtOf(device).map(time -> new Summary(time.toInstant(ZoneOffset.UTC)));
  }

  @Override
  public Optional<Content> content(UUID device) {
    return repository
        .findContentByDevice(device)
        .map(
            row ->
                new Content(
                    List.of(mapper.readValue(row.ridden(), String[].class)),
                    List.of(mapper.readValue(row.visited(), String[].class)),
                    List.of(mapper.readValue(row.journeys(), Journey[].class)),
                    row.updatedAt().toInstant(ZoneOffset.UTC)));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean lockForWrite(UUID device) {
    return repository.lockDevice(device).isPresent();
  }
}
