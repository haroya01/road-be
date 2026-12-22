package com.haroya.road.timetable;

import com.haroya.road.common.ApiException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/timetables")
class TimetableController {
  private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z]{1,64}");
  private static final MediaType SQLITE = MediaType.valueOf("application/vnd.sqlite3");
  private final Path directory;

  TimetableController(
      @Value("${road.timetable.directory:${java.io.tmpdir}/road-timetables}") Path directory) {
    this.directory = directory;
  }

  @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> current() throws IOException {
    try {
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noCache())
          .body(Files.readAllBytes(directory.resolve("current.json")));
    } catch (NoSuchFileException e) {
      throw notFound();
    }
  }

  @GetMapping("/{version}")
  ResponseEntity<Resource> file(@PathVariable String version) {
    if (!VERSION.matcher(version).matches()) throw notFound();
    var file = new FileSystemResource(directory.resolve(version + ".sqlite.gz"));
    if (!file.isReadable()) throw notFound();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
        .contentType(SQLITE)
        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
        .body(file);
  }

  private static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "not_found");
  }
}
