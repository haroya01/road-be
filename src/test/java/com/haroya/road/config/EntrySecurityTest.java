package com.haroya.road.config;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import jakarta.servlet.Filter;
import jakarta.servlet.SessionTrackingMode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.ui.DefaultLoginPageGeneratingFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.test.context.TestPropertySource;

@IntegrationTest
class EntrySecurityTest {
  @Autowired ServletWebServerApplicationContext context;
  @LocalServerPort int port;
  @Autowired QueryContracts contracts;

  Connector[] connectors() {
    return ((TomcatWebServer) context.getWebServer()).getTomcat().getService().findConnectors();
  }

  @Test
  void noDefaultUserOrLogin(@Autowired FilterChainProxy proxy) {
    assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    assertThat(proxy.getFilterChains())
        .flatExtracting(chain -> chain.getFilters())
        .noneMatch(
            filter ->
                filter instanceof UsernamePasswordAuthenticationFilter
                    || filter instanceof BasicAuthenticationFilter
                    || filter instanceof DefaultLoginPageGeneratingFilter);
  }

  @Test
  void defaultConnectorOnlyUnlessEnabled() {
    boolean enabled =
        context.getEnvironment().getProperty("road.admin.enabled", Boolean.class, false);
    assertThat(connectors()).hasSize(enabled ? 2 : 1);
    assertThat(context.containsBean("internalChain")).isEqualTo(enabled);
    assertThat(context.containsBean("adminChain")).isEqualTo(enabled);
  }

  @Test
  void onlyApiHostServesApiAndHealth() throws Exception {
    for (String host : List.of("other.test", "admin.test", "localhost.other.test")) {
      denied(port, host, "GET /api/me");
      denied(port, host, "GET /actuator/health");
      denied(port, host, "GET /test/number?value=1");
    }
    denied(port, "localhost", "POST /actuator/health");
    denied(port, "localhost", "GET /actuator/health/db");
    denied(port, "localhost", "GET /actuator/env");
    closedPaths(port, "localhost");
    closedPaths(port, "admin.test");
  }

  @Test
  void cookiesAndForwardingCannotAuthenticateOrChangeApiHost() throws Exception {
    String response = exchange(port, "localhost", "GET /api/me");
    assertThat(response)
        .startsWith("HTTP/1.1 401 ")
        .contains("application/json", "{\"error\":\"unauthorized\"}");
    assertThat(response).doesNotContainIgnoringCase("cache-control:");
  }

  @Test
  void answersToSignedRequestsAreNeverStored() throws Exception {
    for (String path : List.of("/api/me", "/api/missing")) {
      assertThat(exchange(port, "localhost", "GET " + path, "Authorization: Bearer unknown\r\n"))
          .as(path)
          .containsIgnoringCase("cache-control: no-cache, no-store");
      assertThat(exchange(port, "localhost", "GET " + path))
          .as(path)
          .doesNotContainIgnoringCase("cache-control:");
    }
  }

  @Test
  void missingApiResourceKeepsJsonStatus() throws Exception {
    assertThat(exchange(port, "localhost", "GET /api/missing"))
        .startsWith("HTTP/1.1 404 ")
        .contains("application/json", "{\"error\":\"http_4xx\"}");
  }

  @Test
  void errorDispatchNeverReturnsHtml() throws Exception {
    assertThat(exchange(port, "localhost", "GET /api/missing", "Accept: text/html\r\n"))
        .startsWith("HTTP/1.1 404 ")
        .contains("application/json", "{\"error\":\"http_4xx\"}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api//me", "/api/me;x=1", "/api/%2e%2e/admin", "/api/me%25"})
  void firewallRejectsAmbiguousPaths(String path) throws Exception {
    assertThat(exchange(port, "localhost", "GET " + path)).startsWith("HTTP/1.1 400 ");
  }

  void closedPaths(int target, String host) throws Exception {
    for (String request :
        List.of(
            "GET /login",
            "POST /login",
            "GET /login/webauthn",
            "POST /login/webauthn",
            "GET /webauthn/register",
            "POST /webauthn/register/options",
            "POST /webauthn/authenticate/options",
            HttpMethod.DELETE + " /webauthn/register/1",
            "POST /logout",
            "GET /admin/login",
            "GET /admin/cases",
            "POST /admin/auth/verify",
            "GET /admin/assets/main.js",
            "POST /enroll/register",
            "GET /error",
            "GET /")) {
      denied(target, host, request);
    }
  }

  void denied(int target, String host, String request) throws Exception {
    assertThat(exchange(target, host, request))
        .as("%s %s %s", target, host, request)
        .startsWith("HTTP/1.1 404 ")
        .endsWith("\r\n\r\n");
  }

  String exchange(int target, String host, String request) throws Exception {
    return exchange(target, host, request, "");
  }

  String exchange(int target, String host, String request, String extra) throws Exception {
    String headers =
        request
            + " HTTP/1.1\r\nHost: "
            + host
            + "\r\n"
            + extra
            + "Forwarded: host=admin.test:8443;proto=https\r\nX-Forwarded-Port: 8443\r\nX-Forwarded-Host: localhost\r\nCookie: __Host-admin=a; __Host-enroll=b\r\nConnection: close\r\n\r\n";
    String response =
        contracts.capture("config-entry", () -> send(target, headers)).value().getBody();
    assertThat(response)
        .doesNotContainIgnoringCase("location:", "set-cookie:", "www-authenticate:", "text/html");
    return response;
  }

  private ResponseEntity<String> send(int target, String headers) throws java.io.IOException {
    try (var socket = new Socket("localhost", target)) {
      socket.setSoTimeout(5000);
      socket.getOutputStream().write(headers.getBytes(US_ASCII));
      String raw = new String(socket.getInputStream().readAllBytes(), US_ASCII);
      var result = ResponseEntity.status(Integer.parseInt(raw.split(" ", 3)[1]));
      raw.lines()
          .skip(1)
          .takeWhile(line -> !line.isEmpty())
          .forEach(
              line -> {
                int colon = line.indexOf(':');
                result.header(line.substring(0, colon), line.substring(colon + 1).strip());
              });
      return result.body(raw);
    }
  }
}

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0"
    })
@Import(AdminEntrySecurityTest.Probe.class)
class AdminEntrySecurityTest extends EntrySecurityTest {
  @TestConfiguration(proxyBeanMethods = false)
  static class Probe {
    @Bean
    FilterRegistrationBean<Filter> selectedChain(FilterChainProxy proxy) {
      Filter filter =
          (request, response, chain) -> {
            var selected =
                proxy.getFilterChains().stream()
                    .filter(c -> c.matches((HttpServletRequest) request))
                    .findFirst()
                    .orElseThrow();
            ((HttpServletResponse) response)
                .setHeader(
                    "X-Test-Chain", String.valueOf(proxy.getFilterChains().indexOf(selected)));
            chain.doFilter(request, response);
          };
      var registration = new FilterRegistrationBean<>(filter);
      registration.addUrlPatterns("/api/me");
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
      return registration;
    }
  }

  @Test
  void sessionCookieIsHostOnly() {
    var servlet = context.getServletContext();
    assertThat(servlet.getEffectiveSessionTrackingModes())
        .containsExactly(SessionTrackingMode.COOKIE);
    var cookie = servlet.getSessionCookieConfig();
    assertThat(cookie.getName()).isEqualTo("__Host-admin");
    assertThat(cookie.isSecure()).isTrue();
    assertThat(cookie.isHttpOnly()).isTrue();
    assertThat(cookie.getDomain()).isNull();
    assertThat(cookie.getPath()).isEqualTo("/");
  }

  @Test
  void deviceCannotActAtEitherAdminEntrance(@Autowired JdbcTemplate jdbc) throws Exception {
    try (var devices = new DeviceFixture(jdbc)) {
      var issued = DeviceFixture.issue(jdbc, "entry");
      String credential = issued.get("token").asString();
      devices.track(MessageDigest.getInstance("SHA-256").digest(credential.getBytes(US_ASCII)));
      String header = "Authorization: Bearer " + credential + "\r\n";
      assertThat(exchange(port, "admin.test", "POST /admin/cases/1", header))
          .startsWith("HTTP/1.1 404 ");
      assertThat(exchange(internalPort(), "admin.test:8443", "POST /enroll/register", header))
          .startsWith("HTTP/1.1 404 ");
    }
  }

  int internalPort() {
    return Arrays.stream(connectors())
        .mapToInt(Connector::getLocalPort)
        .filter(p -> p != port)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void internalConnectorOwnsEveryHostAndPath() throws Exception {
    assertThat(connectors()).hasSize(2);
    int internal = internalPort();
    assertThat(internal).isPositive();
    assertThat(exchange(port, "admin.test:8443", "GET /api/me")).contains("X-Test-Chain: 1");
    assertThat(exchange(port, "localhost:" + internal, "GET /api/me")).contains("X-Test-Chain: 2");
    for (String host : List.of("localhost", "admin.test:8443", "unknown.test")) {
      assertThat(exchange(internal, host, "GET /api/me")).contains("X-Test-Chain: 0");
      denied(internal, host, "GET /api/me");
      denied(internal, host, "GET /actuator/health");
      denied(internal, host, "GET /test/number?value=1");
      closedPaths(internal, host);
    }
    denied(port, "admin.test:8443", "GET /api/me");
  }
}
