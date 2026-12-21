package com.haroya.road.flag;

interface FlagPhotoStore {
  void save(long flag, byte[] jpeg);
}
