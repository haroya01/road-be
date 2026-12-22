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

  private record Row(ModerationCase item, LocalDateTime time) {}

  private record Counts(
      long pending,
      long automatic,
      LocalDateTime oldest,
      UUID number,
      String reason,
      Long frequency) {}

  @Override
  public Page page(Queue queue, Kind kind, Cursor after) {
    String time =
        switch (queue) {
          case PENDING, AUTO -> "c.firstAt";
          case HIDDEN -> "c.hiddenAt";
          case CLOSED -> "d.decidedAt";
        };
    String from =
        switch (queue) {
          case CLOSED ->
              """
          join CaseDecision d on d.caseNumber=c.number and d.roundNo=c.roundNo-1
          where c.pendingCount=0 and (c.hiddenAt is null or d.decision=CLOSE)
          """;
          case AUTO -> "where c.firstAt is not null and c.hiddenBy=AUTO";
          default -> "where " + time + " is not null";
        };
    String filter = kind == null ? "" : " and c.kind=:kind";
    String seek =
        after == null
            ? ""
            : " and (%1$s > :time or (%1$s = :time and c.number > :number))".formatted(time);
    var query =
        em.createQuery(
            "select c,"
                + time
                + " from ModerationCase c "
                + from
                + filter
                + seek
                + " order by "
                + time
                + ",c.number",
            Row.class);
    if (kind != null) query.setParameter("kind", Report.kindName(kind));
    if (after != null)
      query.setParameter("time", after.time()).setParameter("number", after.number());
    var rows = query.setMaxResults(SIZE + 1).getResultList();
    var visible = rows.stream().limit(SIZE).toList();
    var counts =
        em.createQuery(
                """
        select s.pending,s.automatic,s.oldest,d.num,d.reason,d.frequency
        from (select count(*) as pending,count(case when p.hiddenBy=AUTO then 1 end) as automatic,
              min(p.firstAt) as oldest from ModerationCase p where p.firstAt is not null) s
        left join (select c.number as num,r.reason as reason,count(r.id) as frequency
           from ModerationCase c join Report r on r.kind=c.kind and r.target=c.target
           and r.roundNo=case when c.pendingCount>0 then c.roundNo else c.roundNo-1 end
           where c.number in :numbers group by c.number,r.reason) d on 1=1
        order by d.frequency desc,d.reason
        """,
                Counts.class)
            .setParameter("numbers", visible.stream().map(r -> r.item.number()).toList())
            .getResultList();
    var reasons = new HashMap<UUID, List<Reason>>();
    for (var d : counts)
      if (d.number != null)
        reasons
            .computeIfAbsent(d.number, k -> new ArrayList<>())
            .add(new Reason(d.reason, d.frequency));
    var items =
        visible.stream()
            .map(
                r ->
                    r.item.summary(
                        reasons.getOrDefault(r.item.number(), List.of()),
                        queue == Queue.CLOSED ? r.time : null))
            .toList();
    var next =
        rows.size() > SIZE ? new Cursor(visible.getLast().time, items.getLast().number()) : null;
    var totals = counts.getFirst();
    return new Page(items, next, totals.pending, totals.automatic, totals.oldest);
  }

  private record Address(String kind, String key) {}

  @Override
  public Optional<Target> target(UUID number) {
    return Optional.ofNullable(
            em.createQuery(
                    "select c.kind,c.target from ModerationCase c where c.number=:number",
                    Address.class)
                .setParameter("number", number)
                .getSingleResultOrNull())
        .map(a -> new Target(Kind.valueOf(a.kind.toUpperCase(java.util.Locale.ROOT)), a.key));
  }

  @Override
  public Optional<Summary> detail(UUID number, Long round) {
    var item = em.find(ModerationCase.class, number);
    if (item == null) return Optional.empty();
    var summary = item.summary(List.of());
    long selected = round == null ? summary.latestRound() : round;
    var reasons =
        em.createQuery(
                """
       select r.reason,count(r.id) from Report r
       where r.kind=:kind and r.target=:target and r.roundNo=:round
       group by r.reason order by count(r.id) desc,r.reason
       """,
                Reason.class)
            .setParameter("kind", Report.kindName(summary.kind()))
            .setParameter("target", summary.target())
            .setParameter("round", selected)
            .getResultList();
    return Optional.of(item.summary(reasons));
  }

  @Override
  public History history(UUID number, long round, long afterId) {
    var reports =
        em.createQuery(
                """
      select r.id,r.reason,r.note,r.reportedNickname,r.createdAt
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
            expectedVersion,
            decision,
            LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC),
            decision == Decision.DISMISS
                && item.summary(List.of()).hiddenBy() != HiddenBy.NONE
                && em.find(CaseEvidence.class, new CaseEvidence.Key(number, 0)) != null));
    em.flush();
    return item.summary(List.of());
  }
}
