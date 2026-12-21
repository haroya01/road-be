package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;

import io.queryaudit.core.contract.CapturedQueries;
import io.queryaudit.core.contract.QueryContractScope;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.concurrent.Callable;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

public final class QueryContracts {
  private final QueryContractScope scope;

  QueryContracts(QueryContractScope scope) {
    this.scope = scope;
  }

  public <T> CapturedQueries<T> capture(String id, Callable<T> work) throws Exception {
    try (var output = new RequestOutput()) {
      var captured = scope.capture(id, work);
      scope.verify(captured);
      if (!captured.queries().isEmpty()) {
        var path = scope.location().resolve(id + ".sql");
        assertThat(captured.queries())
            .extracting(q -> q.sql().strip().replaceAll("\\s+", " "))
            .containsExactlyElementsOf(Files.readAllLines(path));
      }
      JsonNode event = null;
      if (captured.value() instanceof ResponseEntity<?> response) {
        event =
            output.find(
                response.getHeaders().get("X-Request-Id"), response.getStatusCode().value());
        if (response.getStatusCode().isError()
            && response.getBody() instanceof JsonNode body
            && body.has("error")) {
          String code = body.get("error").asString();
          assertThat(event.get("error_code").asString())
              .as(id)
              .isEqualTo(code.equals("report") ? "other" : code);
        }
        if (id.equals("device-register") && response.getBody() instanceof JsonNode body) {
          output.excludes(body.get("token").asString());
          output.excludes(body.get("mark").asString());
        }
        if (id.equals("find-challenge-issue") && response.getBody() instanceof JsonNode body) {
          output.excludes(body.get("challenge").asString());
        }
        if (id.equals("record-put-cooldown")) {
          assertThat(event.get("status").asInt()).isEqualTo(429);
          assertThat(event.get("error_code").asString()).isEqualTo("cooldown");
          assertThat(event.get("route").asString()).isEqualTo("/api/me/record");
        }
        if (id.equals("moderation-report-create")) {
          assertThat(event.get("route").asString()).isEqualTo("/api/people/{mark}/reports");
        }
      } else if (captured.value() instanceof HttpResponse<?> response) {
        event = output.find(response.headers().allValues("X-Request-Id"), response.statusCode());
      }
      if (event != null) {
        assertThat(event.get("sql_count").asInt()).as(id).isEqualTo(captured.queries().size());
        if (event.get("status").asInt() == 204 || event.get("status").asInt() == 304)
          assertThat(event.get("response_size").asString()).isEqualTo("empty");
      }
      return captured;
    }
  }
}
