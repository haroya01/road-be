package com.haroya.road.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PACKAGE)
public @interface RoadModule {
  String name();

  String[] allowedDependencies();

  String[] exposedPackages();

  String[] tables();
}
