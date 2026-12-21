package examples.bad.common.logging;

import java.util.List;
import java.util.Map;

public record BadEvent(String text) {
  public void object(Object input) {}

  public void nested(List<? extends Map<String, Object[]>> input) {}

  public void args(boolean... input) {}

  public void dto(Bypass input) {}

  public void error(Throwable input) {}

  public void number(long input) {}
}
