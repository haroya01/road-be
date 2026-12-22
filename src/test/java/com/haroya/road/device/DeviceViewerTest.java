package com.haroya.road.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolverComposite;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

@IntegrationTest
class DeviceViewerTest {
  @Autowired Devices devices;
  @Autowired DeviceDirectory directory;
  @Autowired QueryContracts contracts;
  @Autowired RequestMappingHandlerAdapter adapter;
  private DeviceFixture fixture;

  @BeforeEach
  void setup(@Autowired JdbcTemplate jdbc) {
    fixture = new DeviceFixture(jdbc);
  }

  @AfterEach
  void cleanup() {
    fixture.close();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "Basic invalid", "Bearer", "Bearer ", "Bearer invalid", "Bearer 1-2-3-4-5"})
  void missingOrMalformedCredentialsAreAnonymousWithoutSql(String header) throws Exception {
    var viewer = contracts.capture("device-viewer-anonymous", () -> resolve(header)).value();
    assertThat(viewer.isAnonymous()).isTrue();
    assertThat(viewer.id()).isNull();
    assertThat(viewer.mark()).isNull();
  }

  @Test
  void malformedBearerCannotAuthenticateEvenWithARegisteredToken() throws Exception {
    var token = register("malformed").token();
    for (var header :
        List.of("Basic " + token, "Bearer \t" + token, "Bearer " + token + " extra")) {
      var viewer = contracts.capture("device-viewer-anonymous", () -> resolve(header)).value();
      assertThat(viewer).isEqualTo(Viewer.anonymous());
    }
  }

  @Test
  void unknownTokenIsAnonymousAfterOneLookup() throws Exception {
    String header = "Bearer " + UUID.randomUUID();
    var viewer = contracts.capture("device-viewer-unknown", () -> resolve(header)).value();
    assertThat(viewer).isEqualTo(Viewer.anonymous());
  }

  @Test
  void registeredTokenResolvesToIdAndStoredMark() throws Exception {
    var issued = register("viewer");
    var expected = author(issued);
    var viewer =
        contracts.capture("device-viewer-known", () -> resolve("Bearer " + issued.token())).value();
    assertThat(viewer.isAnonymous()).isFalse();
    assertThat(viewer).isEqualTo(new Viewer(expected.id(), expected.mark()));
  }

  @Test
  void viewerRequiresBothIdAndMarkOrNeither() {
    assertThatThrownBy(() -> new Viewer(UUID.randomUUID(), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Viewer(null, "mark")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void looksUpAuthorByMark() throws Exception {
    var expected = author(register("author"));
    var found = contracts.capture("device-directory-mark", () -> directory.byMark(expected.mark()));
    assertThat(found.value()).contains(expected);
  }

  @Test
  void missingMarkReturnsEmpty() throws Exception {
    var found =
        contracts.capture("device-directory-missing", () -> directory.byMark("0000000000000000"));
    assertThat(found.value()).isEmpty();
  }

  @Test
  void batchSkipsMissingAndRepeatedIdsInFirstRequestedOrder() throws Exception {
    var first = author(register("first"));
    var second = author(register("second"));
    var missing = UUID.randomUUID();
    for (var order : List.of(List.of(first, second), List.of(second, first))) {
      var ids =
          List.of(order.getFirst().id(), missing, order.getLast().id(), order.getFirst().id());
      var found = contracts.capture("device-directory-batch", () -> directory.findAll(ids)).value();
      assertThat(found).containsExactlyElementsOf(order);
      assertThatThrownBy(found::clear).isInstanceOf(UnsupportedOperationException.class);
    }
  }

  @Test
  void hiddenAuthorsKeepTheirPlaceAndMarkButLoseTheirName(
      @Autowired ProfileReview review, @Autowired TransactionTemplate tx) throws Exception {
    var first = author(register("first"));
    var second = author(register("second"));
    var ids = List.of(second.id(), UUID.randomUUID(), first.id(), second.id());
    tx.executeWithoutResult(status -> review.setHidden(second.mark(), true));
    var masked = new Author(second.id(), "匿名", second.mark());
    assertThat(contracts.capture("device-directory-batch", () -> directory.findAll(ids)).value())
        .containsExactly(masked, first);
    assertThat(directory.byMark(second.mark())).contains(masked);
    tx.executeWithoutResult(status -> review.setHidden(second.mark(), false));
    assertThat(directory.findAll(ids)).containsExactly(second, first);
  }

  @Test
  void batchWithNoMatchesStillUsesOneQuery() throws Exception {
    var ids = List.of(UUID.randomUUID());
    var found = contracts.capture("device-directory-unmatched", () -> directory.findAll(ids));
    assertThat(found.value()).isEmpty();
  }

  @Test
  void emptyBatchSkipsSql() throws Exception {
    var found = contracts.capture("device-directory-empty", () -> directory.findAll(List.of()));
    assertThat(found.value()).isEmpty();
  }

  private Devices.Issued register(String nickname) {
    var issued = devices.register(java.util.UUID.randomUUID(), nickname);
    fixture.track(DeviceHashes.tokenHash(issued.token()));
    return issued;
  }

  private Author author(Devices.Issued issued) {
    UUID id = fixture.idFor(DeviceHashes.tokenHash(issued.token()));
    return new Author(id, issued.nickname(), issued.mark());
  }

  private record Arguments(Viewer viewer) {}

  private Viewer resolve(String header) throws Exception {
    var request = new MockHttpServletRequest();
    if (header != null) request.addHeader(HttpHeaders.AUTHORIZATION, header);
    var parameter = new MethodParameter(Arguments.class.getDeclaredConstructor(Viewer.class), 0);
    var resolvers =
        new HandlerMethodArgumentResolverComposite().addResolvers(adapter.getArgumentResolvers());
    return (Viewer)
        resolvers.resolveArgument(parameter, null, new ServletWebRequest(request), null);
  }
}
