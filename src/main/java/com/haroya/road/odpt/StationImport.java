package com.haroya.road.odpt;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
class StationImport {
  private final EntityManager em;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final Instant end;

  StationImport(EntityManager em, ObjectMapper mapper, Clock clock, FeedPolicy policy) {
    this.em = em;
    this.mapper = mapper;
    this.clock = clock;
    end = FeedTime.earlier(StationInfoController.END, policy.challengeEnd());
  }

  Instant expiry() {
    return end;
  }

  @Transactional(rollbackFor = IOException.class)
  public void load(Path dir, String id, Map<String, Instant> fetched) throws IOException {
    var run = em.find(StationRun.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (run == null) throw new IllegalArgumentException();
    var operator = Operator.select(mapper, id, "").getFirst();
    if (operator.challenge() != run.challenge) throw new IllegalStateException();
    check(run.challenge);
    em.unwrap(Session.class).setJdbcBatchSize(32);
    var batch = new Batch(id, run.challenge);
    var files = new StationFiles(mapper, operator, batch::add);
    files.read(dir.resolve(id), run);
    batch.flush();
    batch.validate();
    batch.delete(List.copyOf(batch.old.keySet()));
    run.changed = batch.changed + batch.old.size();
    run.stationsFetchedAt = fetched.get("Station");
    run.surveysFetchedAt = fetched.get("PassengerSurvey");
    run.timetablesFetchedAt = fetched.get("StationTimetable");
    em.merge(run);
    em.flush();
    check(run.challenge);
  }

  private void check(boolean challenge) {
    if (challenge && !clock.instant().isBefore(end))
      throw new IllegalStateException("Station import expired");
  }

  @Transactional
  public void purge() {
    if (clock.instant().isBefore(end)) return;
    em.createQuery(
            "update StationRun set skipped=0,changed=0,stations=0,surveys=0,timetables=0 where challenge=true")
        .executeUpdate();
    em.createQuery(
            "delete from StationData where operatorId in (select operatorId from StationRun where challenge=true)")
        .executeUpdate();
  }

  private final class Batch {
    private final Map<String, String> old = new HashMap<>();
    private final List<StationData> pending = new ArrayList<>();
    private final List<String> replaced = new ArrayList<>();
    private int changed;

    private final boolean challenge;
    private final Map<String, Integer> previous = new HashMap<>();
    private final Map<String, Integer> current = new HashMap<>();

    Batch(String id, boolean challenge) {
      this.challenge = challenge;
      for (var row :
          em.createQuery(
                  "select code, revision, serviceDay from StationData where operatorId=:id",
                  Object[].class)
              .setParameter("id", id)
              .getResultList()) {
        old.put((String) row[0], (String) row[1]);
        previous.merge((String) row[2], 1, Integer::sum);
      }
    }

    void validate() {
      previous.forEach(
          (day, count) -> {
            if (current.getOrDefault(day, 0) * 2L < count)
              throw new IllegalArgumentException("Incomplete station mapping");
          });
    }

    void add(StationData data) {
      current.merge(data.serviceDay, 1, Integer::sum);
      String revision = old.remove(data.code);
      if (data.revision.equals(revision)) return;
      if (revision != null) replaced.add(data.code);
      pending.add(data);
      changed++;
      if (pending.size() >= 32) flush();
    }

    void delete(List<String> codes) {
      if (!codes.isEmpty())
        em.createQuery("delete from StationData where code in :codes")
            .setParameter("codes", codes)
            .executeUpdate();
    }

    void flush() {
      check(challenge);
      delete(replaced);
      pending.forEach(em::persist);
      em.flush();
      em.clear();
      replaced.clear();
      pending.clear();
    }
  }
}
