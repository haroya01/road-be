package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.api.Viewer;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HiddenAuthorsTest {
  @Test
  void singlePostAndFeedExcludeTheViewerFromTheSameSuspensions() {
    var author = UUID.randomUUID();
    var other = UUID.randomUUID();
    var suspended = Set.of(author, other);
    var hidden = new HiddenAuthors(() -> suspended);
    var reader = new Viewer(UUID.randomUUID(), "reader");
    var self = new Viewer(author, "author");

    assertThat(hidden.from(reader)).isSameAs(suspended);
    assertThat(hidden.from(Viewer.anonymous())).isSameAs(suspended);
    assertThat(hidden.from(self)).containsExactly(other);
    assertThat(hidden.hides(reader.id(), author)).isTrue();
    assertThat(hidden.hides(self.id(), author)).isFalse();
    assertThat(hidden.hides(self.id(), other)).isTrue();
  }
}
