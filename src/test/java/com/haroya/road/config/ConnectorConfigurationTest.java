package com.haroya.road.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;

class ConnectorConfigurationTest {
  private final ConnectorConfiguration config = new ConnectorConfiguration();

  @ParameterizedTest
  @ValueSource(strings = {"", "API.test", " "})
  void requiresSeparateHost(String host) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> config.entryPoints("api.test", true, host, 8081));
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 65536})
  void rejectsInvalidPorts(int port) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> config.entryPoints("api.test", true, "admin.test", port));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 8081, 65535})
  void usesConfiguredPort(int port) {
    var factory = new TomcatServletWebServerFactory();
    config.entryPoints("api.test", true, "admin.test", port).customize(factory);
    assertThat(factory.getAdditionalConnectors())
        .singleElement()
        .satisfies(connector -> assertThat(connector.getPort()).isEqualTo(port));
  }
}
