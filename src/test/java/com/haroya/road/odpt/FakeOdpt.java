package com.haroya.road.odpt;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

final class FakeOdpt implements AutoCloseable {
  private final HttpServer server;
  final List<String> requests = new CopyOnWriteArrayList<>();
  volatile int status = 200;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  volatile Predicate<String> affected = uri -> true;
  volatile String body = "[]";
  volatile CountDownLatch release = new CountDownLatch(0);
  final CountDownLatch entered = new CountDownLatch(1);
  volatile String railway =
      """
      [{"owl:sameAs":"odpt.Railway:Toei.Shinjuku","odpt:operator":"odpt.Operator:Toei",
        "odpt:stationOrder":[
          {"odpt:index":1,"odpt:station":"odpt.Station:Toei.Shinjuku.A","odpt:stationTitle":{"ja":"篠崎"}},
          {"odpt:index":2,"odpt:station":"odpt.Station:Toei.Shinjuku.B","odpt:stationTitle":{"ja":"瑞江"}}]}]
      """;

  FakeOdpt() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(executor);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            String uri =
                URLDecoder.decode(exchange.getRequestURI().toString(), StandardCharsets.UTF_8);
            requests.add(uri);
            boolean selected = affected.test(uri);
            entered.countDown();
            try {
              if (selected) release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            int code = selected ? status : 200;
            String result = code == 200 && uri.contains("/odpt:Railway?") ? railway : body;
            if (uri.contains("odpt.Operator:Keio")) {
              result =
                  result
                      .replace("Toei.Shinjuku", "Keio.Keio")
                      .replace("odpt.Operator:Toei", "odpt.Operator:Keio")
                      .replace("篠崎", "初台")
                      .replace("瑞江", "幡ヶ谷");
            }
            byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
  }

  String base() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  long count(String name) {
    return requests.stream().filter(r -> r.contains("/odpt:" + name + "?")).count();
  }

  long callsFor(String operator) {
    return requests.stream().filter(r -> r.contains("odpt.Operator:" + operator + "&")).count();
  }

  @Override
  public void close() {
    release.countDown();
    server.stop(0);
    executor.close();
  }
}
