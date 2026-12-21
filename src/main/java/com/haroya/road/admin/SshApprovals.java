package com.haroya.road.admin;

import static com.haroya.road.admin.Operator.require;
import static java.nio.charset.StandardCharsets.UTF_8;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Entity
@Table(name = "admin_approvals")
class ConsumedApproval {
  @Id String id;
  String purpose;
  Instant consumedAt;

  protected ConsumedApproval() {}

  ConsumedApproval(String id, String purpose, Instant now) {
    this.id = id;
    this.purpose = purpose;
    consumedAt = now;
  }
}

@Component
class SshApprovals {
  private final Path directory;
  private final Clock clock;

  SshApprovals(@Value("${road.admin.approval-dir:/run/road-admin}") Path directory, Clock clock) {
    this.directory = directory;
    this.clock = clock;
  }

  synchronized ConsumedApproval verify(String purpose, String value) {
    require(value != null && value.matches("[0-9a-f-]{36}\\.[a-zA-Z0-9_-]{32,64}"));
    String id = value.substring(0, 36);

    var file = directory.resolve(id);
    try {
      require(UUID.fromString(id).toString().equals(id));
      var parts = Files.readString(file).split(" ", -1);
      require(parts.length == 3 || parts.length == 4);
      Instant issued = Instant.ofEpochSecond(Long.parseLong(parts[1]));
      Instant now = clock.instant();
      if (now.isBefore(issued) || !now.isBefore(issued.plusSeconds(300))) {
        Files.deleteIfExists(file);
        throw new Operator.Denied();
      }
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(value.substring(37).getBytes(UTF_8));
      if (!MessageDigest.isEqual(HexFormat.of().parseHex(parts[2]), digest)
          || !parts[0].equals(purpose)) {
        int failures = parts.length == 3 ? 1 : Integer.parseInt(parts[3]) + 1;
        if (failures >= 5) Files.delete(file);
        else Files.writeString(file, parts[0] + " " + parts[1] + " " + parts[2] + " " + failures);
        throw new Operator.Denied();
      }
      return new ConsumedApproval(id, purpose, issued);
    } catch (IOException | NoSuchAlgorithmException | IllegalArgumentException e) {
      throw new Operator.Denied();
    }
  }

  synchronized void discard(ConsumedApproval approval) {
    try {
      Files.deleteIfExists(directory.resolve(approval.id));
    } catch (IOException ignored) {
      return;
    }
  }
}
