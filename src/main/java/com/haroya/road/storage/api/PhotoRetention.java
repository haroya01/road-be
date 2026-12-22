package com.haroya.road.storage.api;

import java.util.List;

public interface PhotoRetention {
  void purge();

  List<String> retained(List<String> keys);
}
