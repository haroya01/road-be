package com.haroya.road.device;

import com.haroya.road.device.api.CurrentDevice;
import java.util.List;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
class DeviceArgumentResolver implements HandlerMethodArgumentResolver, WebMvcConfigurer {
  private final Devices devices;

  DeviceArgumentResolver(Devices devices) {
    this.devices = devices;
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(this);
  }

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return parameter.getParameterType() == CurrentDevice.class;
  }

  @Override
  public CurrentDevice resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer container,
      NativeWebRequest request,
      WebDataBinderFactory binderFactory) {
    return devices.require(request.getHeader(HttpHeaders.AUTHORIZATION));
  }
}
