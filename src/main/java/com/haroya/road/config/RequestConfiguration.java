package com.haroya.road.config;

import com.haroya.road.common.logging.LogOutput;
import com.haroya.road.common.web.RequestFilter;
import com.haroya.road.common.web.RequestHealth;
import com.haroya.road.common.web.RequestRoutes;
import com.haroya.road.common.web.RequestSql;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.util.Arrays;
import org.hibernate.cfg.SessionEventSettings;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.handler.MappedInterceptor;

@Configuration(proxyBeanMethods = false)
class RequestConfiguration {
  @Bean
  RequestHealth requestHealth(FilterRegistrationBean<RequestFilter> registration) {
    return registration.getFilter().health();
  }

  @Bean
  FilterRegistrationBean<RequestFilter> requestLogging(Clock clock) {
    var registration = new FilterRegistrationBean<>(new RequestFilter(System::nanoTime, clock));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    registration.setDispatcherTypes(
        DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
    registration.setAsyncSupported(true);
    return registration;
  }

  @Bean
  WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> requestAccessLog(
      FilterRegistrationBean<RequestFilter> registration, LogOutput output) {
    return factory ->
        factory.addEngineValves(new RequestAccessLog(registration.getFilter(), output.requests()));
  }

  @Bean
  MappedInterceptor requestRoutesInterceptor(RequestRoutes routes) {
    return new MappedInterceptor(null, routes);
  }

  @Bean
  HibernatePropertiesCustomizer requestSql() {
    return properties ->
        properties.put(
            SessionEventSettings.AUTO_SESSION_EVENTS_LISTENER, RequestSql.Listener.class.getName());
  }

  @Bean
  SmartInitializingSingleton checkSql(
      EntityManagerFactory factory, FilterRegistrationBean<RequestFilter> registration) {
    return () -> {
      var options = factory.unwrap(SessionFactoryImplementor.class).getSessionFactoryOptions();
      registration
          .getFilter()
          .measurementEnabled(
              Arrays.stream(options.buildSessionEventListeners())
                  .anyMatch(RequestSql.Listener.class::isInstance));
    };
  }
}
