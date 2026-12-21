package com.haroya.road.note;

interface CardImageStore {
  void put(long cardId, String role, int position, byte[] jpeg);
}
