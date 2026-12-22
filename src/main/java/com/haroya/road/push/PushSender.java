package com.haroya.road.push;

import com.haroya.road.push.api.Notices.State;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class PushSender implements AutoCloseable {
  private static final int BATCH = 200;
  private final PushStore store;
  private final Apns apns;
  private final AtomicBoolean busy = new AtomicBoolean();
  private volatile boolean closed;

  PushSender(PushStore store, Apns apns) {
    this.store = store;
    this.apns = apns;
  }

  @Scheduled(initialDelay = 20, fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
  void poll() {
    if (closed || !busy.compareAndSet(false, true)) return;
    Thread.ofVirtual()
        .name("push")
        .start(
            () -> {
              try {
                deliver();
              } finally {
                busy.set(false);
              }
            });
  }

  void deliver() {
    var notice = store.sending();
    if (notice == null) return;
    long last = notice.lastId;
    var message = message(notice);
    while (!closed) {
      var devices = store.next(last, notice.maxId, BATCH);
      if (devices.isEmpty()) {
        store.finish(notice.id, State.SENT);
        return;
      }
      var outcome = deliver(message, devices);
      if (outcome.denied()) {
        store.finish(notice.id, State.STOPPED);
        return;
      }
      last = devices.getLast().id();
      store.progress(notice.id, last, outcome.sent(), outcome.failed(), outcome.gone());
    }
  }

  static Apns.Message message(PushNotice notice) {
    return new Apns.Message(notice.id, notice.title, notice.body, notice.link);
  }

  record Outcome(int sent, int failed, List<Long> gone, boolean denied) {}

  Outcome deliver(Apns.Message message, List<PushDevice.Address> devices) {
    var waiting = devices;
    var gone = new ArrayList<Long>();
    int sent = 0;
    int failed = 0;
    for (int attempt = 0; attempt < 3 && !waiting.isEmpty(); attempt++) {
      if (attempt > 0 && !pause(attempt)) break;
      var results = apns.send(message, waiting);
      if (results.contains(Apns.Result.DENIED)) return new Outcome(sent, failed, gone, true);
      var again = new ArrayList<PushDevice.Address>();
      for (int i = 0; i < results.size(); i++) {
        switch (results.get(i)) {
          case SENT -> sent++;
          case GONE -> gone.add(waiting.get(i).id());
          case RETRY -> again.add(waiting.get(i));
          default -> failed++;
        }
      }
      waiting = again;
    }
    return new Outcome(sent, failed + waiting.size(), gone, false);
  }

  private static boolean pause(int attempt) {
    try {
      Thread.sleep(attempt * 1000L);
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  @Override
  public void close() {
    closed = true;
  }
}
