package com.haroya.road.legacy;

import com.haroya.road.legacy.api.NoteReview;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class DatabaseNoteReview implements NoteReview {
  private final NoteQuery query;
  private final EntityManager em;

  DatabaseNoteReview(NoteQuery query, EntityManager em) {
    this.query = query;
    this.em = em;
  }

  @Override
  public Optional<Detail> inspect(long id) {
    return Optional.ofNullable(em.find(Note.class, id)).map(Note::detail);
  }

  @Override
  public Optional<Detail> lock(long id) {
    return query.lockRoot(id).flatMap(root -> query.lockTarget(root, id)).map(Note::detail);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> author(long id) {
    return Optional.ofNullable(em.find(Note.class, id)).map(Note::deviceId);
  }

  @Override
  public void setHidden(long id, boolean hidden) {
    var note = em.find(Note.class, id);
    if (note == null) throw NoteError.NOT_FOUND.exception();
    note.setHidden(hidden);
  }
}
