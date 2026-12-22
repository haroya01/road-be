package com.haroya.road.common.web;

import java.util.concurrent.TimeUnit;

final class RequestMetrics {
  private RequestMetrics() {}

  static String size(long bytes) {
    if (bytes < 0) return "unknown";
    if (bytes == 0) return "empty";
    if (bytes <= 1024) return "1B-1KiB";
    if (bytes <= 16 * 1024) return "1-16KiB";
    if (bytes <= 256 * 1024) return "16-256KiB";
    if (bytes <= 1024 * 1024) return "256KiB-1MiB";
    return "gt1MiB";
  }

  static boolean slow(String route, boolean multipart, long nanos) {
    if (route.equals("/api/timetables/{version}")) return false;
    return nanos
        >= TimeUnit.MILLISECONDS.toNanos(multipart || route.startsWith("/api/odpt/") ? 2000 : 500);
  }
}
