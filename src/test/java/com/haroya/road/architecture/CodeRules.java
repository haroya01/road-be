package com.haroya.road.architecture;

import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.Set;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.RestControllerAdvice;

final class CodeRules {
  static ArchRule advice(String root) {
    return noClasses()
        .that()
        .resideOutsideOfPackage(root + ".common..")
        .should()
        .beMetaAnnotatedWith(RestControllerAdvice.class)
        .because("put @RestControllerAdvice in " + root + ".common");
  }

  static ArchRule clock(String root) {
    return classes()
        .that()
        .resideOutsideOfPackage(root + ".config..")
        .should(
            new ArchCondition<>("use an injected Clock instead of reading system time") {
              @Override
              public void check(JavaClass type, ConditionEvents events) {
                for (var access : type.getCodeUnitAccessesFromSelf()) {
                  if (systemTime(access.getTarget())) {
                    events.add(violated(access, access.getDescription()));
                  }
                }
              }
            });
  }

  private static boolean systemTime(CodeUnitAccessTarget target) {
    var owner = target.getOwner();
    String name = target.getName();
    var parameters = target.getRawParameterTypes();
    if (owner.isEquivalentTo(Clock.class)) {
      return name.startsWith("system")
          || Set.of("tickMillis", "tickSeconds", "tickMinutes").contains(name);
    }
    if (owner.getPackageName().startsWith("java.time") && name.equals("now")) {
      return parameters.stream().noneMatch(p -> p.isEquivalentTo(Clock.class));
    }
    return switch (owner.getName()) {
      case "java.lang.System" -> name.equals("currentTimeMillis") || name.equals("nanoTime");
      case "java.time.InstantSource" -> name.equals("system");
      case "java.util.Date", "java.util.GregorianCalendar" ->
          name.equals("<init>") && parameters.isEmpty();
      case "java.util.Calendar" -> name.equals("getInstance");
      default -> false;
    };
  }

  static final ArchRule noDirectSql =
      classes()
          .should(
              new ArchCondition<>("use JPA without JdbcTemplate, JdbcClient or native SQL") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                  for (var dep : type.getDirectDependenciesFromSelf()) {
                    var target = dep.getTargetClass().getBaseComponentType();
                    if (target.isAssignableTo(JdbcTemplate.class)
                        || target.isAssignableTo(JdbcClient.class)) {
                      events.add(violated(dep, dep.getDescription()));
                    }
                  }
                  for (var access : type.getCodeUnitAccessesFromSelf()) {
                    if (access.getTargetOwner().isAssignableTo(EntityManager.class)
                        && access.getTarget().getName().equals("createNativeQuery")) {
                      events.add(violated(access, access.getDescription()));
                    }
                  }
                  for (var method : type.getMethods()) {
                    if (method.isMetaAnnotatedWith(NativeQuery.class)
                        || method
                            .tryGetAnnotationOfType(Query.class)
                            .map(Query::nativeQuery)
                            .orElse(false)) {
                      events.add(violated(method, method.getFullName() + " declares native SQL"));
                    }
                  }
                }
              });
}
