package com.haroya.road.architecture;

import static com.tngtech.archunit.core.domain.JavaModifier.PUBLIC;
import static com.tngtech.archunit.library.modules.syntax.ModuleDependencyScope.consideringOnlyDependenciesBetweenModules;
import static com.tngtech.archunit.library.modules.syntax.ModuleRuleDefinition.modules;

import com.haroya.road.common.RoadModule;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.cycle_detection.CycleDetector;
import com.tngtech.archunit.library.cycle_detection.Edge;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

final class ModuleRules {
  static final ArchRule allowedDependencies =
      modules()
          .definedByAnnotation(RoadModule.class)
          .should()
          .respectTheirAllowedDependenciesDeclaredIn(
              "allowedDependencies", consideringOnlyDependenciesBetweenModules())
          .because("declare each required module in the caller's @RoadModule.allowedDependencies");
  static final ArchRule exposedPackages =
      modules()
          .definedByAnnotation(RoadModule.class)
          .should()
          .onlyDependOnEachOtherThroughPackagesDeclaredIn("exposedPackages")
          .because("use only the target module's exposed API");
  static final ArchRule noCycles =
      modules().definedByAnnotation(RoadModule.class).should().beFreeOfCycles();

  private final String root;
  private final JavaClasses classes;
  private final Map<String, RoadModule> declarations = new TreeMap<>();

  ModuleRules(String root, JavaClasses classes) {
    this.root = root;
    this.classes = classes;
    for (var type : classes) {
      type.tryGetAnnotationOfType(RoadModule.class)
          .ifPresent(module -> declarations.put(type.getPackageName(), module));
    }
  }

  private String topPackage(JavaClass type) {
    String pkg = type.getPackageName();
    if (!pkg.startsWith(root + ".")) return pkg;
    int separator = pkg.indexOf('.', root.length() + 1);
    return separator < 0 ? pkg : pkg.substring(0, separator);
  }

  List<String> declarationErrors() {
    var errors = new TreeSet<String>();
    var names = new HashMap<String, String>();
    for (var entry : declarations.entrySet()) {
      String pkg = entry.getKey();
      RoadModule module = entry.getValue();
      String previous = names.put(module.name(), pkg);
      if (previous != null) {
        errors.add(
            "Duplicate @RoadModule name " + module.name() + " in " + previous + " and " + pkg);
      }
      if (!pkg.equals(root + "." + module.name()) || module.name().contains(".") || shared(pkg)) {
        errors.add(
            pkg
                + ".package-info must declare its top-level feature name instead of "
                + module.name());
      }
      for (String exposed : module.exposedPackages()) {
        if (!exposed.equals(pkg + ".api")) {
          errors.add(pkg + " may expose only " + pkg + ".api, found " + exposed);
        }
      }
    }
    checkDependencies(names.keySet(), errors);
    for (var type : classes) {
      String pkg = topPackage(type);
      if (pkg.equals(root) && !type.getName().equals(root + ".RoadApplication")) {
        errors.add("Move " + type.getName() + " into a feature package");
      } else if (shared(pkg) || pkg.equals(root)) {
        for (var dependency : type.getDirectDependenciesFromSelf()) {
          var target = dependency.getTargetClass().getBaseComponentType();
          if (declarations.containsKey(topPackage(target)) && !exposed(target)) {
            errors.add(dependency.getDescription() + ". Use only the feature's exposed API");
          }
        }
      } else if (!declarations.containsKey(pkg)) {
        errors.add("Declare @RoadModule in " + pkg + ".package-info");
      }
    }
    return List.copyOf(errors);
  }

  private void checkDependencies(Set<String> names, Set<String> errors) {
    var edges = new ArrayList<Edge<String>>();
    for (var module : declarations.values()) {
      for (String dependency : module.allowedDependencies()) {
        if (!names.contains(dependency) || dependency.equals(module.name())) {
          errors.add(
              module.name()
                  + ".allowedDependencies must name another declared module, found "
                  + dependency);
        } else {
          edges.add(Edge.create(module.name(), dependency));
        }
      }
    }
    for (var cycle : CycleDetector.detectCycles(names, edges)) {
      var path = cycle.getEdges().stream().map(Edge::getOrigin).collect(Collectors.joining(" -> "));
      errors.add(
          "Break the allowedDependencies cycle "
              + path
              + " -> "
              + cycle.getEdges().getFirst().getOrigin());
    }
  }

  private boolean shared(String pkg) {
    return pkg.equals(root + ".common") || pkg.equals(root + ".config");
  }

  private boolean exposed(JavaClass type) {
    var module = declarations.get(topPackage(type));
    return module != null
        && Arrays.asList(module.exposedPackages()).contains(type.getPackageName());
  }

  List<String> signatureErrors() {
    var errors = new ArrayList<String>();
    for (var type : classes) {
      if (exposed(type) && type.getModifiers().contains(PUBLIC)) {
        ApiSignatures.check(type, errors);
      }
    }
    return errors;
  }

  TableOwnership tables() {
    return new TableOwnership(classes, declarations);
  }

  List<String> testDependencyErrors(JavaClasses tests) {
    var errors = new ArrayList<String>();
    for (var source : tests) {
      for (var dependency : source.getDirectDependenciesFromSelf()) {
        var target = dependency.getTargetClass().getBaseComponentType();
        String pkg = topPackage(target);
        if (!declarations.containsKey(pkg) || pkg.equals(topPackage(source))) continue;
        if (tests.contain(target.getName())
            && source.getRawSuperclass().filter(target::equals).isPresent()) {
          errors.add(
              dependency.getDescription()
                  + ". Use a fixture instead of extending another module's test");
        } else if (!exposed(target) && !target.getPackageName().equals(pkg + ".fixture")) {
          errors.add(dependency.getDescription() + ". Use the exposed API or " + pkg + ".fixture");
        }
      }
    }
    return errors;
  }
}
