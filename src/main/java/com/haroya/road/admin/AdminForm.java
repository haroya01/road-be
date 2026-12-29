package com.haroya.road.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;

final class AdminForm {
  private AdminForm() {}

  static void checkFields(HttpServletRequest request, Set<String> fields) {
    request
        .getParameterMap()
        .forEach(
            (name, values) -> {
              if (!fields.contains(name) || values.length != 1)
                throw new IllegalArgumentException();
            });
  }
}
