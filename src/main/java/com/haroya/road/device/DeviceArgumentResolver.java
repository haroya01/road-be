package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Suspensions;
import java.util.List;
import java.util.Set;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
class DeviceArgumentResolver implements HandlerMethodArgumentResolver, WebMvcConfigurer {
  private static final Set<HttpMethod> READABLE =
      Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.DELETE);
  private final Devices devices;
  private final Suspensions suspensions;

  DeviceArgumentResolver(Devices devices, Suspensions suspensions) {
    this.suspensions = suspensions;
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
    var device = devices.require(request.getHeader(HttpHeaders.AUTHORIZATION));
    if (suspensions.contains(device.id())
        && !READABLE.contains(((ServletWebRequest) request).getHttpMethod()))
      throw new ApiException(HttpStatus.FORBIDDEN, "suspended");
    return device;
  }
}
