package com.haroya.road.storage.api;

import java.util.List;

public interface PhotoIndex {
  String prefix();

  List<String> referenced(List<String> keys);
}
