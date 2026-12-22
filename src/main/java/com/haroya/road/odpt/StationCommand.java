package com.haroya.road.odpt;

import java.io.IOException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@Profile("station-import")
class StationCommand {
  private final StationArchive archive;
  private final Path directory;
  private final boolean offline;

  StationCommand(
      StationArchive archive,
      @Value(StationExpiry.DIRECTORY) String directory,
      @Value("${road.station.offline:false}") boolean offline) {
    this.archive = archive;
    this.directory = Path.of(directory);
    this.offline = offline;
  }

  @EventListener
  void ready(AvailabilityChangeEvent<ReadinessState> event) throws IOException {
    if (event.getState() != ReadinessState.ACCEPTING_TRAFFIC
        || !(event.getSource() instanceof ConfigurableApplicationContext context)) return;
    archive.sync(directory, offline);
    context.close();
  }
}
