package com.haroya.road.common.web;

import com.haroya.road.common.logging.LogOutput;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@Component
public final class RequestRoutes
    implements HandlerInterceptor, SmartInitializingSingleton, LogOutput.Routes {
  private final ObjectProvider<RequestMappingHandlerMapping> mapping;
  private volatile Set<String> routes = Set.of("UNMATCHED");

  @Override
  public Set<String> patterns() {
    return routes;
  }

  RequestRoutes(
      @Qualifier("requestMappingHandlerMapping")
          ObjectProvider<RequestMappingHandlerMapping> mapping) {
    this.mapping = mapping;
  }

  @Override
  public void afterSingletonsInstantiated() {
    var registered = new HashSet<String>();
    registered.add("UNMATCHED");
    registered.add("/actuator/health");
    for (var info : mapping.getObject().getHandlerMethods().keySet()) {
      for (String pattern : info.getPatternValues()) {
        if (!pattern.equals("/error") && pattern.matches("/[a-zA-Z0-9/_{}.-]{1,159}"))
          registered.add(pattern);
      }
    }
    routes = Set.copyOf(registered);
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    var log = RequestLog.get(request);
    if (log != null
        && request.getDispatcherType() == DispatcherType.REQUEST
        && request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)
            instanceof String pattern
        && routes.contains(pattern)) log.route(pattern);
    return true;
  }
}
