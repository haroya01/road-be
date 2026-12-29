package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CommunityAgreementTest extends CommunityApiFixture {
  private ResponseEntity<JsonNode> measured(String scenario, String path, boolean on)
      throws Exception {
    return contracts
        .capture("community-agreement-" + scenario, () -> agree(reader, path, on))
        .value();
  }

  @Test
  void setsServiceAgreementPerDeviceAndCascadesDeletion() throws Exception {
    long id = reportId();
    String path = id + "/agreement";
    tally(measured("post-off", path, false), 0, false);
    tally(measured("post-on", path, true), 1, true);
    tally(measured("post-on", path, true), 1, true);
    tally(agree(author, path, true), 2, true);
    tally(measured("post-off", path, false), 1, false);
    tally(measured("post-off", path, false), 1, false);
    noContent(delete(author, id));
    rejected(agree(author, path, true), 404, "not_found");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_agreements WHERE post_id = ?", Long.class, id))
        .isZero();
  }

  @Test
  void rejectsZeroMissingAndMurmurIds() {
    long murmur = created(post(author.token(), null, draft())).path("id").asLong();
    rejected(agree(reader, murmur + "/agreement", true), 403, "forbidden");
    rejected(
        agree(reader, "0/agreement?line=" + LINE + "&issuedAt=" + ISSUED, true), 404, "not_found");
    rejected(agree(reader, Long.MAX_VALUE + "/agreement", true), 404, "not_found");
  }

  @Test
  void refusesChangesAtExpiry() throws Exception {
    String path = reportId() + "/agreement";
    clock.set(END.minusNanos(1000));
    tally(agree(reader, path, true), 1, true);
    clock.set(END);
    rejected(measured("expired", path, false), 404, "not_found");
    rejected(agree(author, path, true), 404, "not_found");
  }

  @Test
  void agreementDoesNotRevealTheAuthorToSomeoneWhoBlockedThem() throws Exception {
    String path = reportId() + "/agreement";
    blockAuthor();
    tally(agree(reader, path, true), 1, true);
  }

  @Test
  void rejectsAgreementsOnAnotherServiceByAnAnonymouslyBlockedAuthor() throws Exception {
    long first = reportId();
    clock.set(NOW.plusSeconds(5));
    String path = reportId() + "/agreement";
    noContent(block(reader, first));
    rejected(measured("anonymous-block", path, true), 404, "not_found");
    rejected(measured("anonymous-block", path, false), 404, "not_found");
    tally(agree(author, path, false), 0, false);
  }

  @Test
  void rejectsReportedServices() throws Exception {
    long id = reportId();
    String path = id + "/agreement";
    noContent(report(reader, id, "spam"));
    rejected(measured("reported", path, true), 404, "not_found");
    tally(agree(author, path, true), 1, true);
  }

  @Test
  void keepsEachLineAndAnnouncementSeparate() throws Exception {
    String path = official(LINE, ISSUED);
    String previous = official(LINE, ISSUED.minusMillis(1));
    String otherLine = official("9e3fb91cbf", ISSUED);
    tally(measured("official-on", path, true), 1, true);
    tally(measured("official-on", path, true), 1, true);
    tally(agree(author, path, true), 2, true);
    tally(agree(reader, previous, false), 0, false);
    tally(agree(reader, otherLine, true), 1, true);
    tally(agree(reader, previous, true), 1, true);
    tally(measured("official-off", path, false), 1, false);
    tally(measured("official-off", path, false), 1, false);
    tally(agree(author, previous, true), 2, true);
    tally(agree(author, otherLine, true), 2, true);
  }

  @Test
  void checksOfficialLineAndTimeWindow() throws Exception {
    clock.set(ISSUED);
    for (String invalid :
        List.of(
            official("ffffffffff", ISSUED),
            official(LINE, ISSUED.plusMillis(1)),
            official(LINE, ISSUED.minusSeconds(86400)),
            official(LINE, ISSUED.minusNanos(1)))) {
      rejected(measured("invalid", invalid, true), 404, "not_found");
    }
    tally(agree(reader, official(LINE, ISSUED), true), 1, true);
    tally(agree(reader, official(LINE, ISSUED.minusSeconds(86400).plusMillis(1)), true), 1, true);
  }

  @Test
  void requiresDeviceAndAgreementParameters() throws Exception {
    for (var path : List.of(reportId() + "/agreement", official(LINE, ISSUED))) {
      rejected(
          contracts.capture("community-agreement-anonymous", () -> agree(null, path, true)).value(),
          401,
          "unauthorized");
      rejected(put(reader, path), 400, "missing_parameter");
      rejected(
          put(reader, path + (path.contains("?") ? "&" : "?") + "on=maybe"), 400, "type_mismatch");
    }
    rejected(put(reader, "official/agreement?on=true&line=" + LINE), 400, "missing_parameter");
    rejected(
        put(reader, "official/agreement?on=true&issuedAt=" + ISSUED), 400, "missing_parameter");
    rejected(
        put(reader, "official/agreement?on=true&line=" + LINE + "&issuedAt=bad"),
        400,
        "type_mismatch");
  }

  @Test
  void limitsOfficialRequestsPerDeviceAndMinute() {
    String path = official(LINE, ISSUED);
    for (int i = 0; i < 30; i++) tally(agree(reader, path, true), 1, true);
    rejected(agree(reader, path, true), 429, "cooldown");
    tally(agree(author, path, true), 2, true);
    clock.set(NOW.plusSeconds(60));
    tally(agree(reader, path, false), 1, false);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void concurrentAgreementsAreIdempotent(boolean notice) throws Exception {
    String path = notice ? official(LINE, ISSUED) : reportId() + "/agreement";
    try (var pool = Executors.newFixedThreadPool(2)) {
      for (var pair : List.of(List.of(true, true), List.of(false, false), List.of(false, true))) {
        var barrier = new CyclicBarrier(2);
        var attempts =
            pair.stream()
                .map(
                    on ->
                        pool.submit(
                            () -> {
                              barrier.await(10, TimeUnit.SECONDS);
                              return agree(reader, path, on);
                            }))
                .toList();
        for (int i = 0; i < pair.size(); i++) {
          boolean on = pair.get(i);
          tally(attempts.get(i).get(15, TimeUnit.SECONDS), on ? 1 : 0, on);
        }
      }
    }
    tally(agree(reader, path, false), 0, false);
    tally(agree(author, path, true), 1, true);
  }
}
