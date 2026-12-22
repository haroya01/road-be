package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;

final class Published {
  static final Duration FRESH = Duration.ofSeconds(5);
  static final Duration USABLE = Duration.ofSeconds(60);
  static final Duration PATIENCE = Duration.ofMillis(1500);
  static final int WAITING = 6;

  static final class Page {
    private final byte[] plain;
    private final byte[] gzip;
    private final Instant at;

    Page(byte[] plain, Instant at) {
      this.plain = plain;
      this.at = at;
      gzip = compress(plain);
    }

    byte[] body(boolean compressed) {
      return compressed ? gzip : plain;
    }
  }

  private final Supplier<byte[]> source;
  private final InstantSource clock;
  private final Instant cutoff;
  private final Executor background;
  private final Semaphore waiting = new Semaphore(WAITING);
  private Page page;
  private CompletableFuture<Page> loading;

  Published(Supplier<byte[]> source, InstantSource clock, Instant cutoff, Executor background) {
    this.cutoff = cutoff;
    this.source = source;
    this.clock = clock;
    this.background = background;
  }

  private Page usable(Instant now, Duration age) {
    if (page == null || !now.isBefore(page.at.plus(age))) return null;
    return page.at.isBefore(cutoff) && !now.isBefore(cutoff) ? null : page;
  }

  Page get() {
    CompletableFuture<Page> pending;
    Page spare;
    synchronized (this) {
      Instant now = clock.instant();
      var fresh = usable(now, FRESH);
      if (fresh != null) return fresh;
      if (loading == null) {
        loading = new CompletableFuture<>();
        var started = loading;
        background.execute(() -> load(started));
      }
      spare = usable(now, USABLE);
      pending = loading;
    }
    if (!waiting.tryAcquire()) {
      if (spare != null) return spare;
      throw OdptError.UNAVAILABLE.exception();
    }
    try {
      return spare == null
          ? pending.join()
          : pending.get(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException slow) {
      return spare;
    } catch (CompletionException | ExecutionException failure) {
      if (spare != null) return spare;
      if (failure.getCause() instanceof ApiException known) throw known;
      throw OdptError.UNAVAILABLE.exception();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw OdptError.UNAVAILABLE.exception();
    } finally {
      waiting.release();
    }
  }

  private void load(CompletableFuture<Page> started) {
    try {
      Instant at = clock.instant();
      byte[] plain = source.get();
      var next = new Page(plain, at);
      synchronized (this) {
        page = next;
        loading = null;
      }
      started.complete(next);
    } catch (RuntimeException | Error failure) {
      synchronized (this) {
        loading = null;
      }
      started.completeExceptionally(failure);
    }
  }

  private static byte[] compress(byte[] plain) {
    var bytes = new ByteArrayOutputStream(plain.length / 8 + 64);
    try (var out = new GZIPOutputStream(bytes)) {
      out.write(plain);
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
    return bytes.toByteArray();
  }
}
