package com.haroya.road.legacy;

import static java.util.stream.Collectors.toMap;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.legacy.NoteQuery.Hidden;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class NoteRead {
  private final NoteQuery query;
  private final DeviceDirectory devices;

  NoteRead(NoteQuery query, DeviceDirectory devices) {
    this.query = query;
    this.devices = devices;
  }

  record Page(List<Note.Item> notes, Long total, Long next) {}

  Page timeline(Viewer viewer, NoteQuery.Filter filter, int limit) {
    var hidden = query.hidden(viewer);
    return page(viewer, hidden, null, query.timeline(hidden, filter, limit + 1), limit);
  }

  Page replies(Viewer viewer, long root, long after, int limit) {
    var hidden = query.hidden(viewer);
    if (!query.hasRoot(hidden, root)) throw NoteError.NOT_FOUND.exception();
    return page(viewer, hidden, root, query.replies(hidden, root, after, limit + 1), limit);
  }

  private Page page(Viewer viewer, Hidden hidden, Long root, List<Note> rows, int limit) {
    var notes = rows.subList(0, Math.min(limit, rows.size()));
    Long next = rows.size() > limit ? notes.getLast().id() : null;
    if (notes.isEmpty() && root == null) return new Page(List.of(), null, null);
    var ids = notes.stream().map(Note::id).toList();
    var authors =
        devices.findAll(notes.stream().map(Note::deviceId).toList()).stream()
            .collect(toMap(Author::id, author -> author));
    var likes = query.likes(viewer.id(), ids);
    var counts = query.replyCounts(hidden, root == null ? ids : List.of(root));
    var items =
        notes.stream()
            .map(
                note ->
                    note.item(
                        authors.get(note.deviceId()),
                        viewer.id(),
                        likes.get(note.id()),
                        counts.getOrDefault(note.id(), 0L)))
            .toList();
    return new Page(items, root == null ? null : counts.getOrDefault(root, 0L), next);
  }
}
