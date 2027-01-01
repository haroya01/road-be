package com.haroya.road.odpt;

import com.haroya.road.odpt.OdptRelay.Notice;
import com.haroya.road.odpt.Operator.FeedType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;

final class PartnerNotices {
  private static final String DISRUPTED = "ダイヤ乱れ";
  private static final Pattern DISRUPTION = Pattern.compile("ダイヤが乱れて(?:います|おります)");
  private static final String STOP = "([^\\s、。（）()〜～]+?)";

  private record Silent(Operator operator, String line, Pattern between, Pattern at) {}

  private final StationIndex stations;
  private final List<Silent> lines;

  PartnerNotices(List<Operator> operators, StationIndex stations) throws IOException {
    this.stations = stations;
    var found = new ArrayList<Silent>();
    var rows =
        new ClassPathResource("line-names.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .filter(row -> !row.startsWith("#"))
            .map(row -> row.split("\t", -1))
            .toList();
    for (var operator : operators) {
      if (operator.feeds().contains(FeedType.NOTICES)) continue;
      for (var row : rows) {
        if (!operator.lines().contains(row[0])) continue;
        String name = row[2].startsWith(operator.owner()) ? row[2] : operator.owner() + row[2];
        String head = "(?<![^\\s、。])" + Pattern.quote(name) + "(?:内の?)?\\s*";
        found.add(
            new Silent(
                operator,
                row[0],
                Pattern.compile(head + STOP + "駅?[〜～]" + STOP + "駅間で"),
                Pattern.compile(head + STOP + "駅(?:構内)?で")));
      }
    }
    lines = List.copyOf(found);
  }

  List<Notice> with(List<Notice> notices) {
    var all = new ArrayList<>(notices);
    for (var notice : notices)
      for (String sentence : notice.text().split("(?<=。)"))
        if (DISRUPTION.matcher(sentence).find())
          for (var line : lines) {
            var told = told(line, sentence.strip(), notice);
            if (told != null && !all.contains(told)) all.add(told);
          }
    return List.copyOf(all);
  }

  private Notice told(Silent line, String sentence, Notice notice) {
    if (notice.operator().equals(line.operator.id())) return null;
    String from = null;
    String to = null;
    var between = line.between.matcher(sentence);
    if (between.find()) {
      from = stations.stop(line.line, between.group(1));
      to = stations.stop(line.line, between.group(2));
      if (to == null) return null;
    } else {
      var at = line.at.matcher(sentence);
      if (at.find()) from = stations.stop(line.line, at.group(1));
    }
    if (from == null) return null;
    return new Notice(
        notice.operator(),
        line.line,
        sentence,
        DISRUPTED,
        notice.date(),
        null,
        notice.cause(),
        null,
        from,
        to,
        null,
        notice.timeOfOrigin(),
        notice.checkedAt(),
        notice.providerValidUntil(),
        notice.validUntil());
  }
}
