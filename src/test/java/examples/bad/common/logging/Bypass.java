package examples.bad.common.logging;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.function.Consumer;

class Bypass {
  void wrap(String value) {
    org.slf4j.LoggerFactory.getLogger(getClass()).error(value);
  }

  Consumer<String> loggerReference(org.slf4j.Logger logger) {
    return logger::info;
  }

  void streams(InputStream in) {
    System.setIn(in);
  }

  void slf() {
    org.slf4j.LoggerFactory.getLogger("bad").info("bad");
  }

  void mdc() {
    org.slf4j.MDC.clear();
  }

  void back(ch.qos.logback.classic.Logger logger) {
    logger.warn("bad");
  }

  void jul() {
    java.util.logging.Logger.getGlobal().info("bad");
  }

  void jdk(System.Logger logger) {
    logger.log(System.Logger.Level.INFO, "bad");
  }

  Object factory() {
    return System.getLogger("bad");
  }

  void commons() {
    org.apache.commons.logging.LogFactory.getLog("bad");
  }

  void log4j() {
    org.apache.logging.log4j.LogManager.getLogger();
  }

  void stack(Exception error) {
    error.printStackTrace();
  }

  Consumer<Throwable> reference() {
    return Throwable::printStackTrace;
  }

  void stdout() {
    System.out.println();
  }

  void stderr() {
    System.err.println();
  }

  void redirect(PrintStream stream) {
    System.setOut(stream);
    System.setErr(stream);
  }

  void console() {
    System.console();
  }

  Object descriptor() {
    return new FileOutputStream(FileDescriptor.err);
  }
}
