package com.haroya.road.find.api;

import tools.jackson.databind.JsonNode;

public interface AppProof {
  record Request(String keyId, String payload, String assertion) {}

  record Proven(byte[] keyHash, JsonNode payload) {}

  Proven check(Request request);
}
