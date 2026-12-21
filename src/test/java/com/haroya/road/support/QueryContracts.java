package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;

import io.queryaudit.core.contract.CapturedQueries;
import io.queryaudit.core.contract.QueryContractScope;
import java.nio.file.Files;
import java.util.concurrent.Callable;

public final class QueryContracts {
  private final QueryContractScope scope;

  QueryContracts(QueryContractScope scope) {
    this.scope = scope;
  }

  public <T> CapturedQueries<T> capture(String id, Callable<T> work) throws Exception {
    var captured = scope.capture(id, work);
    scope.verify(captured);
    if (!captured.queries().isEmpty()) {
      var path = scope.location().resolve(id + ".sql");
      assertThat(captured.queries())
          .extracting(q -> q.sql().strip().replaceAll("\\s+", " "))
          .containsExactlyElementsOf(Files.readAllLines(path));
    }
    return captured;
  }
}
