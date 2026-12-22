package com.haroya.road.support;

import com.haroya.road.common.logging.LogOutput;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

final class RequestRoutesReset implements BeforeEachCallback {
  @Override
  public void beforeEach(ExtensionContext context) {
    var application = SpringExtension.getApplicationContext(context);
    application.getAutowireCapableBeanFactory().autowireBean(application.getBean(LogOutput.class));
  }
}
