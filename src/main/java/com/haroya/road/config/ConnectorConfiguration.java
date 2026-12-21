package com.haroya.road.config;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;

@Configuration(proxyBeanMethods = false)
class ConnectorConfiguration {
  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> entryPoints(
      @Value("${road.api.host}") String apiHost,
      @Value("${road.admin.enabled}") boolean enabled,
      @Value("${road.admin.host:}") String adminHost,
      @Value("${road.admin.internal-port}") int port) {
    Assert.hasText(apiHost, "Missing API host");
    if (enabled) {
      Assert.hasText(adminHost, "Missing admin host");
      Assert.isTrue(!apiHost.equalsIgnoreCase(adminHost), "Admin and API hosts must differ");
      Assert.isTrue(port >= 0 && port <= 65535, "Invalid internal port");
    }
    return factory -> {
      Connector internal = enabled ? new Connector() : null;
      if (internal != null) {
        internal.setPort(port);
        factory.addAdditionalConnectors(internal);
      }
      factory.addInitializers(
          context -> context.addListener(new EntryListener(internal, adminHost, apiHost)));
    };
  }

  private record EntryListener(Connector internal, String adminHost, String apiHost)
      implements ServletRequestListener {
    @Override
    public void requestInitialized(ServletRequestEvent event) {
      var request = event.getServletRequest();
      request.setAttribute(EntryPoint.class.getName(), classify(request));
    }

    private EntryPoint classify(ServletRequest request) {
      if (internal != null && request.getLocalPort() == internal.getLocalPort())
        return EntryPoint.INTERNAL;
      String host = request.getServerName();
      if (internal != null && adminHost.equalsIgnoreCase(host)) return EntryPoint.ADMIN;
      return apiHost.equalsIgnoreCase(host) ? EntryPoint.API : EntryPoint.UNKNOWN;
    }
  }
}
