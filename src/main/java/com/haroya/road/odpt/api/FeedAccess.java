package com.haroya.road.odpt.api;

public interface FeedAccess {
  record Count(boolean required, long passed, long missing, long refused) {}

  Count count();
}
