package com.haroya.road.push;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.push.api.Notices;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
class OperatorNotices implements Notices {
  static final int MAX_TITLE = 60;
  static final int MAX_BODY = 200;
  private static final String FESTIVAL = "festival:";
  private final PushStore store;
  private final PushSender sender;
  private final Apns apns;
  private final DeviceDirectory devices;
  private final List<Link> links;

  OperatorNotices(PushStore store, PushSender sender, Apns apns, DeviceDirectory devices)
      throws IOException {
    this.store = store;
    this.sender = sender;
    this.apns = apns;
    this.devices = devices;
    links =
        new ClassPathResource("push/festivals.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .map(row -> row.split("\t", -1))
            .map(row -> new Link(FESTIVAL + row[0], row[1], row[2]))
            .toList();
  }

  @Override
  public boolean ready() {
    return apns.bearer() != null;
  }

  @Override
  public long subscribers() {
    return store.devices();
  }

  @Override
  public List<Link> links() {
    return links;
  }

  private Link link(String id) {
    return links.stream().filter(link -> link.id().equals(id)).findFirst().orElse(null);
  }

  private static String text(String value, int max) {
    String text = value == null ? "" : value.strip();
    if (text.isEmpty()
        || text.codePointCount(0, text.length()) > max
        || text.codePoints().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("notice");
    return text;
  }

  @Override
  public UUID create(String title, String body, String link) {
    String target = link == null || link.isBlank() ? null : link;
    if (target != null && link(target) == null) throw new IllegalArgumentException("link");
    var id = UUID.randomUUID();
    store.create(
        new PushNotice(id, text(title, MAX_TITLE), text(body, MAX_BODY), target, store.time()));
    return id;
  }

  private Item item(PushNotice n) {
    return new Item(
        UUID.fromString(n.id),
        n.title,
        n.body,
        link(n.link),
        n.state,
        n.createdAt,
        n.startedAt,
        n.finishedAt,
        n.sent,
        n.failed,
        n.removed);
  }

  @Override
  public List<Item> recent() {
    return store.recent().stream().map(this::item).toList();
  }

  @Override
  public Optional<Item> find(UUID id) {
    return Optional.ofNullable(store.find(id)).map(this::item);
  }

  @Override
  public Delivery test(UUID id, String nickname) {
    var notice = store.find(id);
    if (notice == null) throw new IllegalArgumentException("notice");
    var targets = devices.named(nickname).map(author -> store.of(author.id())).orElse(List.of());
    if (targets.isEmpty()) return Delivery.NO_DEVICE;
    var outcome = sender.deliver(PushSender.message(notice), targets);
    store.remove(outcome.gone());
    if (outcome.denied()) return Delivery.REJECTED;
    if (outcome.sent() > 0) return Delivery.SENT;
    return outcome.failed() > 0 ? Delivery.UNAVAILABLE : Delivery.NO_DEVICE;
  }

  @Override
  public boolean start(UUID id) {
    return ready() && store.start(id);
  }
}
