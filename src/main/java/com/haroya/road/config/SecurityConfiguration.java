package com.haroya.road.config;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.CacheControlHeadersWriter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

  @Bean
  @Order(30)
  SecurityFilterChain apiChain(HttpSecurity http) throws Exception {
    return stateless(http, pathPattern("/api/**"));
  }

  @Bean
  @Order(40)
  SecurityFilterChain healthChain(HttpSecurity http) throws Exception {
    return stateless(http, pathPattern(HttpMethod.GET, "/actuator/health"));
  }

  @Bean
  @Order(45)
  SecurityFilterChain errorChain() {
    return new DefaultSecurityFilterChain(
        request ->
            EntryPoint.API.matches(request)
                && request.getDispatcherType() == DispatcherType.ERROR
                && "/error".equals(request.getRequestURI())
                && request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String,
        (request, response, chain) ->
            chain.doFilter(
                new HttpServletRequestWrapper((HttpServletRequest) request) {
                  @Override
                  public String getHeader(String name) {
                    return HttpHeaders.ACCEPT.equalsIgnoreCase(name)
                        ? MediaType.APPLICATION_JSON_VALUE
                        : super.getHeader(name);
                  }

                  @Override
                  public Enumeration<String> getHeaders(String name) {
                    return HttpHeaders.ACCEPT.equalsIgnoreCase(name)
                        ? Collections.enumeration(List.of(MediaType.APPLICATION_JSON_VALUE))
                        : super.getHeaders(name);
                  }
                },
                response));
  }

  @Bean
  @Order(50)
  SecurityFilterChain fallbackChain() {
    return closed(AnyRequestMatcher.INSTANCE);
  }

  @Bean
  WebSecurityCustomizer rejectedRequests() {
    return web ->
        web.requestRejectedHandler((request, response, exception) -> response.setStatus(400));
  }

  private static SecurityFilterChain closed(RequestMatcher matcher) {
    return new DefaultSecurityFilterChain(
        matcher,
        (request, response, chain) -> {
          var http = (HttpServletResponse) response;
          http.setStatus(404);
          http.setHeader("Cache-Control", "no-store");
        });
  }

  static SecurityFilterChain stateless(HttpSecurity http, RequestMatcher paths) throws Exception {
    return http.securityMatcher(
            request ->
                EntryPoint.API.matches(request)
                    && request.getDispatcherType() != DispatcherType.ERROR
                    && paths.matches(request))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .requestCache(AbstractHttpConfigurer::disable)
        .csrf(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .headers(
            headers ->
                headers
                    .cacheControl(cache -> cache.disable())
                    .addHeaderWriter(
                        new DelegatingRequestMatcherHeaderWriter(
                            request -> request.getHeader(HttpHeaders.AUTHORIZATION) != null,
                            new CacheControlHeadersWriter())))
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .build();
  }
}
