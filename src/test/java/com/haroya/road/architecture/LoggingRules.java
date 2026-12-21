package com.haroya.road.architecture;

import static com.tngtech.archunit.core.domain.JavaModifier.PUBLIC;
import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import java.util.Set;
import java.util.stream.Stream;

final class LoggingRules {
  private static final String OUTPUT = "com.haroya.road.common.logging.LogOutput";
  private static final String FILTER = "com.haroya.road.common.logging.OutputFilter";
  private static final Set<String> BACKENDS =
      Set.of(
          "org.slf4j.",
          "ch.qos.logback.",
          "org.apache.logging.log4j.",
          "org.apache.log4j.",
          "org.apache.commons.logging.",
          "java.util.logging.",
          "org.springframework.boot.logging.");
  static final ArchRule output =
      classes()
          .should(
              new ArchCondition<>("use the approved log output") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                  for (var dep : type.getDirectDependenciesFromSelf()) {
                    String name = dep.getTargetClass().getBaseComponentType().getName();
                    if ((BACKENDS.stream().anyMatch(name::startsWith)
                            && !approved(type.getName(), name))
                        || name.equals("java.lang.System$Logger")
                        || name.equals("java.io.Console")) {
                      events.add(violated(dep, dep.getDescription()));
                    }
                  }
                  for (var access : type.getAccessesFromSelf()) {
                    String name = access.getTarget().getName();
                    boolean forbidden =
                        switch (access.getTargetOwner().getName()) {
                          case "java.lang.System" ->
                              Set.of(
                                      "out",
                                      "err",
                                      "in",
                                      "setIn",
                                      "setOut",
                                      "setErr",
                                      "console",
                                      "getLogger")
                                  .contains(name);
                          case "java.io.FileDescriptor" ->
                              Set.of("out", "err", "in").contains(name);
                          default -> name.equals("printStackTrace");
                        };
                    if (forbidden) events.add(violated(access, access.getDescription()));
                  }
                }
              });

  private static boolean approved(String origin, String target) {
    return (origin.equals(OUTPUT) || origin.equals(FILTER))
        && (target.startsWith("ch.qos.logback.")
            || target.startsWith("org.slf4j.")
            || target.equals("org.springframework.boot.logging.logback.StructuredLogEncoder"));
  }

  static final ArchRule inputs =
      classes()
          .that()
          .resideInAPackage("..common.logging..")
          .and()
          .arePublic()
          .should(
              new ArchCondition<>("expose only closed event inputs") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                  Stream.concat(type.getMethods().stream(), type.getConstructors().stream())
                      .filter(m -> m.getModifiers().contains(PUBLIC))
                      .forEach(
                          m -> {
                            if (type.getName().equals(FILTER)
                                && m.getName().equals("decide")
                                && m.getRawParameterTypes().size() == 1
                                && Set.of(
                                        "ch.qos.logback.classic.spi.ILoggingEvent",
                                        "java.lang.Object")
                                    .contains(m.getRawParameterTypes().getFirst().getName()))
                              return;
                            for (var parameter : m.getParameterTypes()) {
                              var raw = parameter.toErasure();
                              if (!raw.isEquivalentTo(boolean.class) && !raw.isEnum()) {
                                events.add(
                                    violated(
                                        m, m.getFullName() + " exposes " + parameter.getName()));
                              }
                            }
                          });
                }
              });
}
