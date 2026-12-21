package com.haroya.road.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;

public enum EntryPoint implements RequestMatcher {
  INTERNAL,
  ADMIN,
  API,
  UNKNOWN;

  @Override
  public boolean matches(HttpServletRequest request) {
    return request.getAttribute(EntryPoint.class.getName()) == this;
  }
}
