package examples.good.config;

import java.time.Clock;

class TimeConfig {
  Clock clock() {
    return Clock.systemUTC();
  }
}
