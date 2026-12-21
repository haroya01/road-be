package com.haroya.road.common.web;

import com.haroya.road.common.logging.LogOutput;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.hibernate.SessionEventListener;

public final class RequestSql {
  private static final ThreadLocal<RequestSql> CURRENT = new ThreadLocal<>();
  private final LongSupplier nanos;
  private boolean known;
  private int count;
  private int active;
  private long total;
  private long max;
  private int maxAt;
  private boolean batch;

  RequestSql(LongSupplier nanos, boolean known) {
    this.nanos = nanos;
    this.known = known;
  }

  interface Binding extends AutoCloseable {
    @Override
    void close();
  }

  Binding bind() {
    var previous = CURRENT.get();
    CURRENT.set(this);
    return () -> {
      if (previous == null) CURRENT.remove();
      else CURRENT.set(previous);
    };
  }

  private synchronized int start(boolean batched) {
    batch |= batched;
    active++;
    return ++count;
  }

  private synchronized void end(int number, long elapsed) {
    if (elapsed < 0 || number == 0) known = false;
    active--;
    total += elapsed;
    if (maxAt == 0 || elapsed > max) {
      max = elapsed;
      maxAt = number;
    }
  }

  public record Snapshot(int count, long totalMs, long maxMs, int maxAt, boolean batch)
      implements LogOutput.Sql {
    @Override
    public boolean slow() {
      return maxMs >= 100;
    }
  }

  synchronized Snapshot snapshot() {
    if (!known || active != 0) return null;
    return new Snapshot(
        count,
        TimeUnit.NANOSECONDS.toMillis(total),
        TimeUnit.NANOSECONDS.toMillis(max),
        maxAt,
        batch);
  }

  public static final class Listener implements SessionEventListener {
    private transient RequestSql owner;
    private int number;
    private long started;
    private boolean batch;

    private void start(boolean batched) {
      owner = CURRENT.get();
      if (owner == null) return;
      number = owner.start(batched);
      batch = batched;
      started = owner.nanos.getAsLong();
    }

    private void end(boolean batched) {
      var current = CURRENT.get();
      if (current != null) {
        current.end(
            current == owner && batch == batched ? number : 0, current.nanos.getAsLong() - started);
      }
      owner = null;
    }

    @Override
    public void jdbcExecuteStatementStart() {
      start(false);
    }

    @Override
    public void jdbcExecuteStatementEnd() {
      end(false);
    }

    @Override
    public void jdbcExecuteBatchStart() {
      start(true);
    }

    @Override
    public void jdbcExecuteBatchEnd() {
      end(true);
    }
  }
}
