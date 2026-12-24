package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

abstract class AdminWebTest {
  private static final AtomicLong TIME = new AtomicLong();
  final Instant start = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(TIME.addAndGet(3600));
  @Autowired ServletWebServerApplicationContext context;
  @LocalServerPort int port;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts queries;

  int internal() {
    return Arrays.stream(
            ((TomcatWebServer) context.getWebServer()).getTomcat().getService().findConnectors())
        .mapToInt(Connector::getLocalPort)
        .filter(p -> p != port)
        .findFirst()
        .orElseThrow();
  }

  class Browser {
    final boolean inside;
    String cookie = "", csrf = "", origin, policy;
    String contract;
    int status;
    ResponseEntity<String> response;

    Browser(boolean inside) throws Exception {
      this.inside = inside;
      origin = inside ? INTERNAL : PUBLIC;
      page();
    }

    Browser measure(String name) {
      contract = "admin-" + name;
      return this;
    }

    void page() throws Exception {
      var html = exchange(inside ? "/enroll" : "/admin/login", null, 200);
      var matcher = Pattern.compile("name=\"csrf\" content=\"([^\"]+)\"").matcher(html);
      assertThat(matcher.find()).isTrue();
      csrf = matcher.group(1);
    }

    JsonNode options(String path) throws Exception {
      var data = JSON.readTree(exchange(path + "/options", "{}", 200));
      assertThat(
              data.at(
                      path.endsWith("register")
                          ? "/authenticatorSelection/userVerification"
                          : "/userVerification")
                  .asString())
          .isEqualTo("required");
      return data;
    }

    String exchange(String path, String body, int expected) throws Exception {
      boolean form =
          body != null
              && (path.equals("/enroll/approve")
                  || path.equals("/admin/logout")
                  || path.startsWith("/admin/cases/")
                  || path.startsWith("/admin/notices")
                  || path.startsWith("/admin/timetables/")
                  || path.startsWith("/admin/recordings/")
                  || path.equals("/admin/cards")
                  || path.startsWith("/admin/people/"));
      if (form && !body.startsWith("_csrf=")) body += "&_csrf=" + csrf;
      String headers =
          (body == null ? "GET " : "POST ")
              + path
              + " HTTP/1.0\r\nHost: "
              + HOST
              + (inside ? ":8443" : "")
              + "\r\nCookie: "
              + cookie
              + "\r\nConnection: close\r\n";
      String request =
          headers
              + (body == null
                  ? "\r\n"
                  : "Origin: "
                      + (form && "no-referrer".equals(policy) ? "null" : origin)
                      + (form ? "" : "\r\nX-CSRF-TOKEN: " + csrf)
                      + "\r\nContent-Type: "
                      + (form ? "application/x-www-form-urlencoded" : "application/json")
                      + "\r\nContent-Length: "
                      + body.getBytes(UTF_8).length
                      + "\r\n\r\n"
                      + body);
      var result =
          contract == null ? send(request) : queries.capture(contract, () -> send(request)).value();
      contract = null;
      response = result;
      status = result.getStatusCode().value();
      if (expected != 0) assertThat(status).as(path).isEqualTo(expected);
      assertThat(result.getHeaders().getCacheControl()).contains("no-store");
      assertThat(result.getHeaders().getFirst("Content-Security-Policy"))
          .contains("frame-ancestors 'none'");
      policy = result.getHeaders().getFirst("Referrer-Policy");
      assertThat(policy).isEqualTo("same-origin");
      for (String c : result.getHeaders().getOrEmpty("Set-Cookie")) {
        assertThat(c)
            .startsWith(inside ? "__Host-enroll=" : "__Host-admin=")
            .contains("Secure", "HttpOnly", "SameSite=Strict", "Path=/")
            .doesNotContain("Domain");
        cookie = c.split(";")[0];
      }
      return result.getBody();
    }

    String upload(String path, byte[] zip, int expected) throws Exception {
      String head =
          "POST %s HTTP/1.0\r\nHost: %s\r\nCookie: %s\r\nOrigin: %s\r\nX-CSRF-TOKEN: %s\r\n"
              .formatted(path, HOST, cookie, origin, csrf);
      head += "Content-Type: application/zip\r\nContent-Length: " + zip.length + "\r\n\r\n";
      var request = new ByteArrayOutputStream();
      request.write(head.getBytes(UTF_8));
      request.write(zip);
      response = send(request.toByteArray());
      assertThat(response.getStatusCode().value()).as(path).isEqualTo(expected);
      return response.getBody();
    }

    ResponseEntity<String> send(String request) throws Exception {
      return send(request.getBytes(UTF_8));
    }

    ResponseEntity<String> send(byte[] request) throws Exception {
      try (var socket = new Socket("localhost", inside ? internal() : port)) {
        socket.setSoTimeout(10000);
        socket.getOutputStream().write(request);
        String[] response =
            new String(socket.getInputStream().readAllBytes(), UTF_8).split("\r\n\r\n", 2);
        var result = ResponseEntity.status(Integer.parseInt(response[0].split(" ")[1]));
        response[0]
            .lines()
            .skip(1)
            .forEach(
                line -> {
                  int colon = line.indexOf(':');
                  result.header(line.substring(0, colon), line.substring(colon + 1).trim());
                });
        return result.body(response[1]);
      }
    }

    void approve(String form, int expected) throws Exception {
      exchange("/enroll/approve", form, expected);
    }
  }

  String issue(String purpose) throws Exception {
    String id = UUID.randomUUID().toString();
    String secret = UUID.randomUUID().toString();
    Path dir = Files.createDirectories(Path.of("build/approval-test"));
    Files.writeString(
        dir.resolve(id),
        purpose
            + " "
            + clock.instant().getEpochSecond()
            + " "
            + HexFormat.of().formatHex(hash(secret.getBytes(UTF_8))));
    return "purpose=" + purpose + "&approval=" + id + "." + secret;
  }
}
