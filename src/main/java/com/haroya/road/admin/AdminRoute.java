package com.haroya.road.admin;

enum AdminRoute {
  UNKNOWN,
  PAGE,
  ASSET,
  VIEW,
  JSON_POST("application/json"),
  FORM_POST("application/x-www-form-urlencoded"),
  SUBMIT("application/x-www-form-urlencoded"),
  BUNDLE("application/zip");

  private static final String NUMBER =
      "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
  private static final String CASE_PATH = "/admin/cases" + NUMBER;
  private static final String NOTICE_PATH = "/admin/notices" + NUMBER;
  private static final String PERSON_PATH = "/admin/people" + NUMBER;
  private static final String TIMETABLE_PATH = "/admin/timetables" + NUMBER;

  private final String contentType;

  AdminRoute() {
    this(null);
  }

  AdminRoute(String contentType) {
    this.contentType = contentType;
  }

  static AdminRoute match(String method, String path, boolean internal) {
    return switch (method) {
      case "GET" -> internal ? enrollmentPage(path) : adminPage(path);
      case "POST" -> internal ? enrollmentPost(path) : adminPost(path);
      default -> UNKNOWN;
    };
  }

  private static AdminRoute enrollmentPage(String path) {
    return switch (path) {
      case "/enroll" -> PAGE;
      case "/enroll/passkey.js", "/enroll/auth.css" -> ASSET;
      default -> UNKNOWN;
    };
  }

  private static AdminRoute enrollmentPost(String path) {
    return switch (path) {
      case "/enroll/approve" -> FORM_POST;
      case "/enroll/register/options",
          "/enroll/register/verify",
          "/enroll/confirm/options",
          "/enroll/confirm/verify" ->
          JSON_POST;
      default -> UNKNOWN;
    };
  }

  private static AdminRoute adminPage(String path) {
    return switch (path) {
      case "/admin/login" -> PAGE;
      case "/admin/assets/passkey.js", "/admin/assets/cards.js", "/admin/assets/auth.css" -> ASSET;
      default -> isView(path) ? VIEW : UNKNOWN;
    };
  }

  private static AdminRoute adminPost(String path) {
    return switch (path) {
      case "/admin/auth/options",
          "/admin/auth/verify",
          "/admin/reauth/options",
          "/admin/reauth/verify" ->
          JSON_POST;
      case "/admin/logout" -> FORM_POST;
      case "/admin/cards/bundle" -> BUNDLE;
      default -> isSubmission(path) ? SUBMIT : UNKNOWN;
    };
  }

  private static boolean isView(String path) {
    return path.equals("/admin/cases")
        || path.matches(CASE_PATH)
        || path.matches(CASE_PATH + "/author")
        || path.equals("/admin/notices")
        || path.matches(NOTICE_PATH)
        || path.equals("/admin/stats")
        || path.equals("/admin/timetables")
        || path.equals("/admin/recordings")
        || path.matches("/admin/recordings/[a-z0-9.-]{1,80}")
        || path.equals("/admin/cards")
        || path.matches("/admin/cards/[A-Za-z0-9-]{1,32}/[0-9a-f]{64}")
        || path.equals("/admin/people")
        || path.matches(PERSON_PATH);
  }

  private static boolean isSubmission(String path) {
    return path.matches(CASE_PATH + "/(decision|photo)")
        || path.equals("/admin/notices")
        || path.matches(NOTICE_PATH + "/(test|send)")
        || path.matches(TIMETABLE_PATH + "/open")
        || path.matches("/admin/timetables/(close|edit)")
        || path.equals("/admin/recordings/handle")
        || path.equals("/admin/cards")
        || path.matches(PERSON_PATH + "/(suspend|lift|survey)");
  }

  boolean post() {
    return contentType != null;
  }

  boolean submission() {
    return this == SUBMIT || this == BUNDLE;
  }

  int maxLength() {
    return this == BUNDLE ? 20 * 1024 * 1024 : 65536;
  }

  boolean accepts(String type) {
    return post() && contentType.equals(type);
  }
}
