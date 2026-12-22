package com.haroya.road.support;

import com.haroya.road.common.logging.LogOutput;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.AutowiredAnnotationBeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.web.server.LocalServerPort;

@IntegrationTest
class RequestRoutesResetTest {
  @LocalServerPort int port;
  @Autowired LogOutput output;

  @RepeatedTest(2)
  void anotherContextDoesNotHideTheseRequests() throws Exception {
    try (var http = HttpClient.newHttpClient();
        var lines = new RequestOutput()) {
      var response =
          http.send(
              HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/events"))
                  .build(),
              HttpResponse.BodyHandlers.discarding());
      lines.find(List.of(response.headers().firstValue("X-Request-Id").orElseThrow()), 200);
    }
    var other = new DefaultListableBeanFactory();
    other.registerSingleton("routes", (LogOutput.Routes) () -> Set.of("UNMATCHED"));
    var injection = new AutowiredAnnotationBeanPostProcessor();
    injection.setBeanFactory(other);
    other.addBeanPostProcessor(injection);
    other.autowireBean(output);
  }
}
