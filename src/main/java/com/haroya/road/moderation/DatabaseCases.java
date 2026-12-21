package com.haroya.road.moderation;

import com.haroya.road.common.ApiException;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class DatabaseCases implements CaseQuery, CaseActions {
  private static final int SIZE = 20;
  private final EntityManager em;
  private final Clock clock;

  DatabaseCases(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Override
  public Page page(Queue queue, Kind kind, Cursor after) {
    String time =
        switch (queue) {
          case PENDING -> "c.firstAt";
          case HIDDEN -> "c.hiddenAt";
        };
    String filter = kind == null ? "" : " and c.kind=:kind";
    String seek =
        after == null
            ? ""
            : " and (%1$s > :time or (%1$s = :time and c.number > :number))".formatted(time);
    var query =
        em.createQuery(
            "from ModerationCase c where "
                + time
                + " is not null"
                + filter
                + seek
                + " order by "
                + time
                + ", c.number",
            ModerationCase.class);
    if (kind != null) query.setParameter("kind", Report.kindName(kind));
    if (after != null)
      query.setParameter("time", after.time()).setParameter("number", after.number());
    var rows = query.setMaxResults(SIZE + 1).getResultList();
    var items = summaries(rows.subList(0, Math.min(SIZE, rows.size())));
    if (rows.size() <= SIZE) return new Page(items, null);
    var last = items.getLast();
    return new Page(
        items,
        new Cursor(queue == Queue.PENDING ? last.firstAt() : last.hiddenAt(), last.number()));
  }

  private record Distribution(UUID number, String reason, long count) {}

  private List<Summary> summaries(List<ModerationCase> rows) {
    if (rows.isEmpty()) return List.of();
    var reasons = new HashMap<UUID, List<Reason>>();
    em.createQuery(
            """
        select c.number,r.reason,count(r.id)
        from ModerationCase c join Report r on r.kind=c.kind and r.target=c.target and r.roundNo=c.roundNo
        where c.number in :numbers
        group by c.number,r.reason order by count(r.id) desc,r.reason
        """,
            Distribution.class)
        .setParameter("numbers", rows.stream().map(ModerationCase::number).toList())
        .getResultList()
        .forEach(
            d ->
                reasons
                    .computeIfAbsent(d.number(), k -> new ArrayList<>())
                    .add(new Reason(d.reason(), d.count())));
    return rows.stream().map(c -> c.summary(reasons.getOrDefault(c.number(), List.of()))).toList();
  }

  @Override
  public Optional<Summary> detail(UUID number) {
    return Optional.ofNullable(em.find(ModerationCase.class, number))
        .map(c -> summaries(List.of(c)).getFirst());
  }

  @Override
  public History history(UUID number, long round, long afterId) {
    var reports =
        em.createQuery(
                """
      select r.id,r.reason,r.note,r.createdAt
      from ModerationCase c join Report r on r.kind=c.kind and r.target=c.target
      where c.number=:number and r.roundNo=:round and r.id>:afterId order by r.id
      """,
                Entry.class)
            .setParameter("number", number)
            .setParameter("round", round)
            .setParameter("afterId", afterId)
            .setMaxResults(SIZE + 1)
            .getResultList();
    var outcome =
        em.createQuery(
                """
      select d.decision,d.previousHiddenBy,d.decidedAt from CaseDecision d
      where d.caseNumber=:number and d.roundNo=:round
      """,
                Outcome.class)
            .setParameter("number", number)
            .setParameter("round", round)
            .getSingleResultOrNull();
    return new History(
        reports.stream().limit(SIZE).toList(),
        outcome,
        reports.size() > SIZE ? reports.get(SIZE - 1).id() : null);
  }

  private ModerationCase locked(UUID number) {
    try {
      return em.find(ModerationCase.class, number, LockModeType.PESSIMISTIC_WRITE);
    } catch (OptimisticLockException e) {
      throw ApiException.conflict("case_version");
    }
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Summary> lock(UUID number) {
    return Optional.ofNullable(locked(number)).map(c -> c.summary(List.of()));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Summary decide(UUID number, long expectedVersion, Decision decision) {
    var item = locked(number);
    if (item == null) throw ApiException.conflict("case_missing");
    em.persist(
        item.decide(
            expectedVersion, decision, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
    em.flush();
    return item.summary(List.of());
  }
}
