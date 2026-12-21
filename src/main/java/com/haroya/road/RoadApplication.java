package com.haroya.road;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class RoadApplication {

  public static void main(String[] args) {
    int status = start(() -> SpringApplication.run(RoadApplication.class, args));
    if (status != 0) System.exit(status);
  }

  static int start(Runnable launch) {
    try {
      launch.run();
      return 0;
    } catch (Throwable failure) {
      return 1;
    }
  }
}
