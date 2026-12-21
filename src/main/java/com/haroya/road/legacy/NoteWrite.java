package com.haroya.road.legacy;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class NoteWrite {
  private final NoteQuery query;
  private final EntityManager em;
  private final DeviceDirectory devices;
  private final Clock clock;

  NoteWrite(NoteQuery query, EntityManager em, DeviceDirectory devices, Clock clock) {
    this.query = query;
    this.em = em;
    this.devices = devices;
    this.clock = clock;
  }

  Note.Item reply(CurrentDevice device, long id, JsonNode body) {
    Note root = query.lockRoot(id);
    if (root.id() != id) throw NoteError.NOT_FOUND.exception();
    query.hidden(new Viewer(device.id(), device.mark())).requireVisible(root);
    if (!body.isString()) throw NoteError.BODY_LENGTH.exception();
    String text =
        TextPolicy.MULTILINE_LF
            .normalize(body.stringValue(), 200)
            .filter(value -> !value.isEmpty())
            .orElseThrow(NoteError.BODY_LENGTH::exception);
    var reply = root.reply(device.id(), text, clock.instant().truncatedTo(ChronoUnit.MICROS));
    em.persist(reply);
    var author = devices.findAll(List.of(device.id())).getFirst();
    return reply.item(author, device.id(), null, 0);
  }

  record LikeState(long id, long likes, boolean liked) {}

  LikeState setLiked(CurrentDevice device, long id, boolean on) {
    Note root = query.lockRoot(id);
    Note reply = root.id() == id ? null : query.lockReply(id, root.id());
    var hidden = query.hidden(new Viewer(device.id(), device.mark()));
    hidden.requireVisible(root);
    if (reply != null) hidden.requireVisible(reply);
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
