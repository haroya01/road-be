package com.haroya.road.odpt;

import java.time.Clock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.TaskUtils;
import org.springframework.stereotype.Component;

@Component
class ReachWarmup {
  private final ReachTimetables timetables;
  private final Clock clock;
  private final AtomicBoolean busy = new AtomicBoolean();

  ReachWarmup(ReachTimetables timetables, Clock clock) {
    this.timetables = timetables;
    this.clock = clock;
  }

  @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = TimeUnit.SECONDS)
  void run() {
    start();
  }

  @Nullable Thread start() {
    if (!busy.compareAndSet(false, true)) return null;
    return Thread.ofVirtual()
        .name("reach")
        .start(
            TaskUtils.decorateTaskWithErrorHandler(
                () -> {
                  try {
                    load();
                  } finally {
                    busy.set(false);
                  }
                },
                null,
                true));
  }

  void load() {
    timetables.at(ServiceDay.at(clock.instant()));
  }
}
