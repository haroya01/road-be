package com.haroya.road.admin;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

class AdminPageTest {
  @ParameterizedTest
  @ValueSource(
      classes = {
        CardController.class,
        CaseController.class,
        DeskController.class,
        NoticeController.class,
        PeopleController.class,
        RecordingController.class,
        TimetableController.class
      })
  void pagesHandleBothKindsOfStorageFailure(Class<?> page) throws Exception {
    var handlers = new ExceptionHandlerMethodResolver(page);
    var unavailable = AdminPage.class.getMethod("unavailable");
    assertThat(handlers.resolveMethod(new DataAccessResourceFailureException("read")))
        .isEqualTo(unavailable);
    assertThat(handlers.resolveMethod(new TransactionSystemException("commit")))
        .isEqualTo(unavailable);
  }

  @Test
  void storageFailureHasNoResponseBody() {
    AdminPage page = new AdminPage() {};
    var response = page.unavailable();
    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(response.hasBody()).isFalse();
  }

  @Test
  void authenticationKeepsItsOwnExceptionHandling() {
    var handlers = new ExceptionHandlerMethodResolver(AdminController.class);
    assertThat(handlers.resolveMethod(new TransactionSystemException("commit"))).isNull();
  }
}
