package com.haroya.road.common.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;
import java.time.Instant;
import java.util.HashMap;

public final class OutputFilter extends Filter<ILoggingEvent> {
  private long rejected;
  volatile LogOutput.Routes routes = () -> java.util.Set.of("UNMATCHED");
  private Instant latest = Instant.MIN;
  private Instant nextReport = Instant.MIN;

  synchronized long rejected() {
    return rejected;
  }

  synchronized long drain() {
    if (rejected == 0 || latest.isBefore(nextReport)) return 0;
    nextReport = latest.plusSeconds(60);
    long count = rejected;
    rejected = 0;
    return count;
  }

  @Override
  public synchronized FilterReply decide(ILoggingEvent event) {
    latest = event.getInstant();
    if (allowed(event)) return FilterReply.ACCEPT;
    rejected++;
    return FilterReply.DENY;
  }

  private boolean allowed(ILoggingEvent event) {
    if (!LogFields.LOGGER.equals(event.getLoggerName())
        || event.getLevel() == null
        || event.getMessage() == null
        || event.getThrowableProxy() != null
        || (event.getArgumentArray() != null && event.getArgumentArray().length != 0)
        || (event.getMarkerList() != null && !event.getMarkerList().isEmpty())
        || !event.getMDCPropertyMap().isEmpty()) return false;
    var pairs = event.getKeyValuePairs();
    boolean request = "http.request".equals(event.getMessage());
    if (pairs == null || pairs.size() > (request ? 20 : 5)) return false;
    var fields = new HashMap<String, Object>();
    for (var pair : pairs) {
      if (pair.key == null || pair.value == null || fields.put(pair.key, pair.value) != null)
        return false;
    }
    return LogFields.valid(event.getMessage(), event.getLevel().toString(), fields)
        && (!request || routes.patterns().contains(fields.get("route")));
  }
}
