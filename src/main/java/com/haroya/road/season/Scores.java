package com.haroya.road.season;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.record.api.RecordWithdrawn;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Scores {
  private final EntityManager em;
  private final PublicRecords records;
  private final PublishedSeasons seasons;
  private final DeviceLifecycle lifecycle;

  Scores(
      DeviceLifecycle lifecycle,
      EntityManager em,
      PublicRecords records,
      PublishedSeasons seasons) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.records = records;
    this.seasons = seasons;
  }

  @Transactional
  void replace(UUID device, ScoreUpload upload) {
    lifecycle.requireActive(device);
    if (!records.lockForWrite(device)) throw SeasonError.PRIVATE.exception();
    Season season = seasons.current(upload.month());
    var completed = upload.completedQuests();
    if (completed != null
        && !season.quests().stream().map(Quest::id).toList().containsAll(completed)) {
      throw SeasonError.COMPLETIONS.exception();
    }

    var score = em.find(MonthlyScore.class, new MonthlyScore.Key(device, season.month()));
    if (score == null) em.persist(new MonthlyScore(device, upload));
    else score.replace(upload);
    em.merge(new AllTimeScore(device, upload.allTimeStations()));
    if (completed == null) return;
    em.flush();
    em.createQuery(
            "delete from QuestCompletion c where c.device = :device and c.seasonMonth = :month")
        .setParameter("device", device)
        .setParameter("month", season.month())
        .executeUpdate();
    for (String id : completed) {
      em.persist(new QuestCompletion(device, season.month(), id));
    }
  }

  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  void withdraw(RecordWithdrawn event) {
    em.createQuery(
            "update MonthlyScore s set s.visible = false where s.device = :device and s.visible = true")
        .setParameter("device", event.device())
        .executeUpdate();
  }
}
