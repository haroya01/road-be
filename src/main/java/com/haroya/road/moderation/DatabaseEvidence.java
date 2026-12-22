package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.moderation.api.EvidenceArchive;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.storage.api.PhotoRetention;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class DatabaseEvidence implements EvidenceArchive, PhotoRetention {
  private final EntityManager em;
  private final PhotoObjects objects;
  private final Clock clock;

  DatabaseEvidence(EntityManager em, PhotoObjects objects, Clock clock) {
    this.em = em;
    this.objects = objects;
    this.clock = clock;
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  @Override
  public void erase(CurrentDevice device) {
    String replacement = UUID.randomUUID().toString();
    em.createQuery(
            "insert into CaseEvidence(caseNumber,position,body,archivedAt) select c.number,0,(select r.reportedNickname from Report r where r.kind=c.kind and r.target=c.target and r.reportedNickname is not null order by r.id desc limit 1),:now from ModerationCase c where c.kind='profile' and c.target=:mark")
        .setParameter("now", now())
        .setParameter("mark", device.mark())
        .executeUpdate();
    em.createQuery(
            "update ModerationCase set target=:replacement,version=version+1 where kind='profile' and target=:mark")
        .setParameter("replacement", replacement)
        .setParameter("mark", device.mark())
        .executeUpdate();
    em.createQuery("update Report set target=:replacement where kind='profile' and target=:mark")
        .setParameter("replacement", replacement)
        .setParameter("mark", device.mark())
        .executeUpdate();
    em.createQuery("update Report set reporter=null,note=null where reporter=:id")
        .setParameter("id", device.id())
        .executeUpdate();
    em.createQuery("delete from Block where blocker=:id or blocked=:id")
        .setParameter("id", device.id())
        .executeUpdate();
  }

  private record Match(String target, UUID number) {}

  private record Row(UUID number, int position, String body, String key) {}

  @Override
  public void preserve(Kind kind, List<Original> originals) {
    if (originals.isEmpty()) return;
    var targets = originals.stream().map(o -> Long.toString(o.id())).distinct().toList();
    var matches =
        em
            .createQuery(
                "select c.target,c.number from ModerationCase c where c.kind=:kind and c.target in :targets order by c.number",
                Match.class)
            .setParameter("kind", Report.kindName(kind))
            .setParameter("targets", targets)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList()
            .stream()
            .collect(Collectors.toMap(Match::target, Match::number));
    var obsolete = new ArrayList<String>();
    var positions = new HashMap<UUID, Integer>();
    var rows = new ArrayList<Row>();
    for (var o : originals) {
      var number = matches.get(Long.toString(o.id()));
      if (o.photo() != null && (number == null || !o.visiblePhoto())) obsolete.add(o.photo());
      if (number != null && (o.visiblePhoto() || !positions.containsKey(number))) {
        int position = positions.merge(number, 1, Integer::sum) - 1;
        rows.add(
            new Row(
                number,
                position,
                position == 0 ? o.body() : null,
                o.visiblePhoto() ? o.photo() : null));
      }
    }
    objects.deleteAfterCommit(obsolete);
    if (rows.isEmpty()) return;
    em.createQuery("update ModerationCase set version=version+1 where number in :numbers")
        .setParameter("numbers", matches.values())
        .executeUpdate();
    insert(rows);
  }

  private void insert(List<Row> rows) {
    String values =
        IntStream.range(0, rows.size())
            .mapToObj(i -> "(:n%1$d,:p%1$d,:b%1$d,:k%1$d,:now)".formatted(i))
            .collect(Collectors.joining(","));
    var query =
        em.createQuery(
                "insert into CaseEvidence(caseNumber,position,body,objectKey,archivedAt) values "
                    + values)
            .setParameter("now", now());
    for (int i = 0; i < rows.size(); i++) {
      var r = rows.get(i);
      query
          .setParameter("n" + i, r.number())
          .setParameter("p" + i, r.position())
          .setParameter("b" + i, r.body())
          .setParameter("k" + i, r.key());
    }
    query.executeUpdate();
  }

  private record Part(String body, String key) {}

  @Override
  public Optional<Evidence> read(UUID number) {
    var rows =
        em.createQuery(
                "select e.body,e.objectKey from CaseEvidence e where e.caseNumber=:number order by e.position",
                Part.class)
            .setParameter("number", number)
            .getResultList();
    if (rows.isEmpty()) return Optional.empty();
    return Optional.of(
        new Evidence(rows.getFirst().body(), rows.getFirst().key() == null ? 0 : rows.size()));
  }

  @Override
  public Optional<byte[]> photo(UUID number, int position) {
    return Optional.ofNullable(
            em.createQuery(
                    "select e.objectKey from CaseEvidence e where e.caseNumber=:number and e.position=:position",
                    String.class)
                .setParameter("number", number)
                .setParameter("position", position)
                .getSingleResultOrNull())
        .flatMap(objects::get);
  }

  @Override
  @Transactional(readOnly = true)
  public List<String> retained(List<String> keys) {
    return em.createQuery(
            "select objectKey from CaseEvidence where objectKey in :keys", String.class)
        .setParameter("keys", keys)
        .getResultList();
  }

  @Override
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void purge() {
    var cutoff = now().minusDays(90);
    em.createQuery(
            """
      update Report r set r.note=null where r.note is not null and exists (
        select 1 from ModerationCase c join CaseDecision d on d.caseNumber=c.number
        where c.kind=r.kind and c.target=r.target and d.roundNo=r.roundNo and d.decidedAt<=:cutoff)
      """)
        .setParameter("cutoff", cutoff)
        .executeUpdate();
    em.createQuery(
            """
      update Report r set r.reportedNickname=null where r.reportedNickname is not null and exists (
        select 1 from ModerationCase c join CaseEvidence e on e.caseNumber=c.number
        where c.kind=r.kind and c.target=r.target and c.pendingCount=0 and e.archivedAt<=:cutoff
        and not exists (select 1 from CaseDecision d where d.caseNumber=c.number and d.decidedAt>:cutoff))
      """)
        .setParameter("cutoff", cutoff)
        .executeUpdate();
    em.createQuery(
            """
                delete from CaseEvidence e where e.archivedAt<=:cutoff
                 and exists (select 1 from ModerationCase c where c.number=e.caseNumber and c.pendingCount=0)
                 and not exists (select 1 from CaseDecision d where d.caseNumber=e.caseNumber and d.decidedAt>:cutoff)
            """)
        .setParameter("cutoff", cutoff)
        .executeUpdate();
  }
}
