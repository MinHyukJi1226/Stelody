package com.stelody;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.springframework.core.io.ClassPathResource;

/** Historical pre-release V1, kept as the unchanged prefix of the consolidated initial SQL. */
final class OriginalInitialSchema {
  private static final String LOCATION = create();

  static String location() {
    return LOCATION;
  }

  private static String create() {
    try {
      String current =
          new ClassPathResource("db/migration/V1__initial_schema.sql")
              .getContentAsString(StandardCharsets.UTF_8);
      String marker = "-- Pre-release member-cover extension folded into the initial schema.\n";
      int index = current.indexOf(marker);
      if (index < 0) throw new IllegalStateException("Missing historical initial prefix");
      var directory = Files.createTempDirectory("stelody-original-initial-");
      Files.writeString(directory.resolve("V1__initial_schema.sql"), current.substring(0, index));
      return "filesystem:" + directory;
    } catch (java.io.IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
  }
}
