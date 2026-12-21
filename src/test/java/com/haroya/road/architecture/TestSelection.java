package com.haroya.road.architecture;

import com.haroya.road.common.RoadModule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

public record TestSelection(List<String> patterns, String reason) {
  private static final String ROOT = "com.haroya.road.";
  private static final Pattern SOURCE =
      Pattern.compile("src/(?:main|test)/java/com/haroya/road/([^/]+)/.+");
  private static final Pattern CONTRACT =
      Pattern.compile("src/test/resources/query-contracts/([^- /]+)-[^/]+\\.(?:contracts|sql)");

  public static TestSelection from(Path root, String base)
      throws IOException, InterruptedException, ClassNotFoundException {
    try {
      String ref =
          base.isEmpty()
              ? git(root, "merge-base", "origin/main", "HEAD").strip()
              : git(root, "rev-parse", "--verify", "--end-of-options", base + "^{tree}").strip();
      return select(graph(root), changed(root, ref));
    } catch (IOException e) {
      return new TestSelection(List.of(), "전체: " + e.getMessage());
    }
  }

  static Map<String, Set<String>> graph(Path root) throws IOException, ClassNotFoundException {
    var graph = new TreeMap<String, Set<String>>();
    try (var paths = Files.list(root.resolve("src/main/java/com/haroya/road"))) {
      for (var path :
          paths.filter(dir -> Files.isRegularFile(dir.resolve("package-info.java"))).toList()) {
        var module =
            Class.forName(ROOT + path.getFileName() + ".package-info")
                .getAnnotation(RoadModule.class);
        if (module != null) graph.put(module.name(), Set.of(module.allowedDependencies()));
      }
    }
    return graph;
  }

  static Set<String> changed(Path root, String ref) throws IOException, InterruptedException {
    var paths = new TreeSet<String>();
    paths.addAll(
        Arrays.asList(
            git(root, "diff", "--no-renames", "--name-only", "-z", ref, "--").split("\0")));
    paths.addAll(
        Arrays.asList(git(root, "ls-files", "--others", "--exclude-standard", "-z").split("\0")));
    paths.remove("");
    return paths;
  }

  private static String git(Path root, String... args) throws IOException, InterruptedException {
    var builder =
        new ProcessBuilder("git")
            .directory(root.toFile())
            .redirectError(ProcessBuilder.Redirect.INHERIT);
    builder.command().addAll(List.of(args));
    var process = builder.start();
    byte[] bytes;
    try (var out = process.getInputStream()) {
      bytes = out.readAllBytes();
    }
    if (process.waitFor() != 0) throw new IOException("git " + args[0] + " 실패");
    return new String(bytes, StandardCharsets.UTF_8);
  }

  static TestSelection select(Map<String, Set<String>> graph, Collection<String> paths) {
    var selected = new TreeSet<String>();
    for (String path : paths) {
      var source = SOURCE.matcher(path);
      var contract = CONTRACT.matcher(path);
      String module =
          source.matches() ? source.group(1) : contract.matches() ? contract.group(1) : "";
      if (!graph.containsKey(module))
        return new TestSelection(List.of(), "전체: " + path.replaceAll("\\p{Cntrl}", "?") + " 변경");
      selected.add(module);
    }
    var reasons = new ArrayList<String>();
    reasons.add(selected.isEmpty() ? "변경 없음" : String.join(", ", selected) + " 변경");
    int size;
    do {
      size = selected.size();
      graph.forEach(
          (module, deps) -> {
            if (!selected.contains(module) && deps.stream().anyMatch(selected::contains)) {
              selected.add(module);
              reasons.add(module + " 의존");
            }
          });
    } while (size != selected.size());
    var patterns =
        new ArrayList<>(
            List.of(ROOT + "architecture.*", ROOT + "support.*", ROOT + "RoadApplicationTest"));
    for (String module : selected) patterns.add(ROOT + module + ".*");
    String scope = selected.isEmpty() ? "기본 검사" : String.join(", ", selected);
    return new TestSelection(patterns, scope + ": " + String.join(" → ", reasons));
  }

  public boolean missed(String className) {
    return !patterns.isEmpty()
        && patterns.stream()
            .noneMatch(
                pattern ->
                    pattern.endsWith("*")
                        ? className.startsWith(pattern.substring(0, pattern.length() - 1))
                        : className.equals(pattern));
  }
}
