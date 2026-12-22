package com.haroya.road.note;

record PopularCursor(long likes, CardCursor card) {
  String encode() {
    return likes + "." + card.encode();
  }

  static PopularCursor decode(String value) {
    if (value == null) return null;
    int separator = value.indexOf('.');
    if (separator < 1 || separator > 19) throw CardError.INVALID.exception();
    try {
      long likes = Long.parseLong(value, 0, separator, 10);
      var cursor = new PopularCursor(likes, CardCursor.decode(value.substring(separator + 1)));
      if (likes < 0 || !cursor.encode().equals(value)) throw CardError.INVALID.exception();
      return cursor;
    } catch (NumberFormatException e) {
      throw CardError.INVALID.exception();
    }
  }
}
