package com.haroya.road.config;

import com.haroya.road.common.logging.LogOutput;
import com.haroya.road.common.web.RequestFilter;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.function.Consumer;
import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

final class RequestAccessLog extends ValveBase implements AccessLog {
  private final RequestFilter filter;
  private final Consumer<LogOutput.HttpRequest> events;
  private boolean attributes;

  RequestAccessLog(RequestFilter filter, Consumer<LogOutput.HttpRequest> events) {
    super(true);
    this.filter = filter;
    this.events = events;
  }

  @Override
  public void invoke(Request request, Response response) throws IOException, ServletException {
    getNext().invoke(request, response);
  }

  @Override
  public void log(Request request, Response response, long time) {
    boolean aborted = response.getCoyoteResponse().getErrorException() instanceof IOException;
    long bytes =
        request.getAttribute(org.apache.coyote.Constants.SENDFILE_FILENAME_ATTR) == null
            ? response.getBytesWritten(false)
            : -1;
    var summary = filter.complete(request, response.getStatus(), time, bytes, aborted);
    if (summary != null) events.accept(summary);
  }

  @Override
  public void setRequestAttributesEnabled(boolean enabled) {
    attributes = enabled;
  }

  @Override
  public boolean getRequestAttributesEnabled() {
    return attributes;
  }
}
