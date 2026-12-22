package com.haroya.road.moderation.api;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EvidenceArchive {
  void erase(CurrentDevice device);

  record Original(long id, String body, String photo, boolean visiblePhoto) {
    public Original(long id, String body, String photo) {
      this(id, body, photo, true);
    }
  }

  record Evidence(String body, int photos) {}

  void preserve(Kind kind, List<Original> originals);

  Optional<Evidence> read(UUID number);

  Optional<byte[]> photo(UUID number, int position);
}
