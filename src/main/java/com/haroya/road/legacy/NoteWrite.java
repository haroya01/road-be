package com.haroya.road.legacy;

import com.haroya.road.common.BannedWords;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.legacy.api.NoteErasure;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class NoteWrite {
  private static final Set<String> REASONS = Set.of("spam", "abuse", "personal", "other");
  private final ReportIntake reports;
  private final NoteQuery query;
  private final EntityManager em;
  private final DeviceDirectory devices;
  private final Clock clock;
  private final DeviceLifecycle lifecycle;
  private final NoteErasure erasure;

  NoteWrite(
      NoteErasure erasure,
      DeviceLifecycle lifecycle,
      NoteQuery query,
      EntityManager em,
      DeviceDirectory devices,
      Clock clock,
      ReportIntake reports) {
    this.erasure = erasure;
    this.lifecycle = lifecycle;
    this.reports = reports;
    this.query = query;
    this.em = em;
    this.devices = devices;
    this.clock = clock;
  }

  void delete(CurrentDevice device, long id) {
    var note = em.find(Note.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (note == null) throw NoteError.NOT_FOUND.exception();
    if (!note.deviceId().equals(device.id())) throw NoteError.FORBIDDEN.exception();
    erasure.preserveThread(id);
    em.remove(note);
  }

  void report(CurrentDevice device, long id, JsonNode reason) {
    if (!reason.isString() || !REASONS.contains(reason.stringValue()))
      throw NoteError.REPORT_REASON.exception();
    lifecycle.requireActive(device.id());
    var target = query.lockVisible(new Viewer(device.id(), device.mark()), id, true);
    if (target.deviceId().equals(device.id())) throw NoteError.REPORT_TARGET.exception();
    if (reports.accept(
        device.id(), ReportIntake.Kind.NOTE, Long.toString(id), reason.stringValue(), null))
      target.setHidden(true);
  }

  Note.Item reply(CurrentDevice device, long id, JsonNode body) {
    lifecycle.requireActive(device.id());
    Note root = query.lockRoot(id).orElseThrow(NoteError.NOT_FOUND::exception);
    if (root.id() != id) throw NoteError.NOT_FOUND.exception();
    query.hidden(new Viewer(device.id(), device.mark())).requireVisible(root);
    if (!body.isString()) throw NoteError.BODY_LENGTH.exception();
    String text =
        TextPolicy.MULTILINE_LF
            .normalize(body.stringValue(), 200)
            .filter(value -> !value.isEmpty())
            .orElseThrow(NoteError.BODY_LENGTH::exception);
    BannedWords.reject(text);
    var reply = root.reply(device.id(), text, clock.instant().truncatedTo(ChronoUnit.MICROS));
    em.persist(reply);
    var author = devices.findAll(List.of(device.id())).getFirst();
    return reply.item(author, device.id(), null, 0);
  }

  record LikeState(long id, long likes, boolean liked) {}

  LikeState setLiked(CurrentDevice device, long id, boolean on) {
    lifecycle.requireActive(device.id());
    query.lockVisible(new Viewer(device.id(), device.mark()), id, false);
    em.createQuery(
            on
                ? """
                  insert into NoteLike (noteId, deviceId) values (:id, :device)
                  on conflict do update set deviceId = excluded.deviceId
                  """
                : "delete from NoteLike where noteId = :id and deviceId = :device")
        .setParameter("id", id)
        .setParameter("device", device.id())
        .executeUpdate();
    var likes = query.likes(device.id(), List.of(id)).get(id);
    return new LikeState(id, likes == null ? 0 : likes.total(), likes != null && likes.mine() > 0);
  }
}
