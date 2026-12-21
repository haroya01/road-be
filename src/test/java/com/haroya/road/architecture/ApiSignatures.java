package com.haroya.road.architecture;

import static com.tngtech.archunit.core.domain.JavaModifier.PUBLIC;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaType;
import jakarta.persistence.Entity;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.data.domain.Page;
import org.springframework.data.repository.Repository;

final class ApiSignatures {
  static void check(JavaClass api, List<String> errors) {
    String name = api.getName();
    checkType(name, api, errors);
    api.getInterfaces().forEach(t -> checkType(name, t, errors));
    api.getSuperclass().ifPresent(t -> checkType(name, t, errors));
    api.getTypeParameters().forEach(t -> checkType(name, t, errors));
    for (var field : api.getAllFields()) {
      if (field.getModifiers().contains(PUBLIC)) {
        checkType(field.getFullName(), field.getType(), errors);
      }
    }
    Stream.concat(api.getAllMethods().stream(), api.getConstructors().stream())
        .filter(member -> member.getModifiers().contains(PUBLIC))
        .forEach(
            member -> {
              String location = member.getFullName();
              checkType(location, member.getReturnType(), errors);
              member.getParameterTypes().forEach(t -> checkType(location, t, errors));
              member.getTypeParameters().forEach(t -> checkType(location, t, errors));
              member.getThrowsClause().getTypes().forEach(t -> checkType(location, t, errors));
            });
  }

  private static void checkType(String location, JavaType type, List<String> errors) {
    for (var raw : type.getAllInvolvedRawTypes()) {
      var c = raw.getBaseComponentType();
      if (c.getName().startsWith("jakarta.persistence.")
          || c.isAnnotatedWith(Entity.class)
          || c.isAssignableTo(Repository.class)
          || c.isAnnotatedWith(org.springframework.stereotype.Repository.class)
          || c.isAssignableTo(Page.class)) {
        errors.add(
            location
                + " exposes "
                + c.getName()
                + ". Use an API type instead of a JPA type, entity, repository or Page");
      }
    }
  }
}
