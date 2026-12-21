package com.haroya.road.find;

import static com.haroya.road.find.AttestInput.ASSERTION;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
class FindController {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();
  private static final Pattern QUEST = Pattern.compile("[\\p{L}\\p{N}_-]{1,128}");
  private final Set<String> stations;
  private final Finds finds;

  FindController(Finds finds) throws IOException {
    this.finds = finds;
    var resource = new ClassPathResource("flag-stations.tsv");
    try (var reader =
        new BufferedReader(
            new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
      stations =
          reader
              .lines()
              .filter(line -> !line.startsWith("#"))
              .map(line -> line.substring(0, line.indexOf('\t')))
              .collect(Collectors.toUnmodifiableSet());
    }
  }

  record Request(String keyId, String payload, String assertion) {}

  record Reply(boolean accepted) {}

  @PostMapping("/api/finds")
  Reply submit(@RequestBody Request request) {
    byte[] id = ASSERTION.decode(request.keyId(), 32, 32);
    byte[] payload = ASSERTION.decode(request.payload(), 1, 4096);
    byte[] assertion = ASSERTION.decode(request.assertion(), 1, 4096);
    try {
      var data = JSON.readTree(payload);
      String quest = data.path("quest").stringValue("");
      if (data.size() != 4
          || !QUEST.matcher(quest).matches()
          || !stations.contains(data.path("station").stringValue(""))) throw ASSERTION.invalid();
      Instant.parse(data.path("foundAt").stringValue(""));
      byte[] challenge = ASSERTION.decode(data.path("challenge").stringValue(""), 32, 32);
      finds.submit(id, quest, challenge, payload, assertion);
      return new Reply(true);
    } catch (JacksonException | DateTimeParseException e) {
      throw ASSERTION.invalid();
    }
  }
}
