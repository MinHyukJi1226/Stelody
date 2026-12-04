package com.stelody.searchcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.stelody.collector.config.CollectorSettings;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@Tag("integration")
class SearchCheckIntegrationTest {
  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17.6-alpine").withInitScript("db/create-test-roles.sql");

  static final UUID SONG = new UUID(1, 1), VIDEO = new UUID(2, 1), MEMBER = new UUID(3, 1);
  static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
  static final String YT = "YT000000001";
  static JdbcTemplate writer;
  DriverManagerDataSource runtime;
  WireMockServer server;
  Instant now;

  @BeforeAll
  static void migrate() {
    var configuration =
        Flyway.configure()
            .dataSource(postgres.getJdbcUrl(), "stelody_migrator", "test-migrator")
            .defaultSchema("app")
            .schemas("app", "session")
            .placeholders(Map.of("runtimeRole", "stelody_app"));
    configuration.target("1").load().migrate();
    assertThat(configuration.target("2").load().migrate().migrationsExecuted).isEqualTo(1);
    assertThat(configuration.load().migrate().migrationsExecuted).isZero();
    writer =
        new JdbcTemplate(
            new DriverManagerDataSource(
                postgres.getJdbcUrl(), "stelody_migrator", "test-migrator"));
  }

  @BeforeEach
  void setup() {
    writer.execute("TRUNCATE app.song_entry, app.member, app.search_visibility_budget CASCADE");
    writer.update(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES(?,'Member','member','ACTIVE')",
        MEMBER);
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type,visibility) VALUES(?,'Song','song','COVER','PUBLISHED')",
        SONG);
    writer.update(
        "INSERT INTO app.song_member(song_id,member_id,position) VALUES(?,?,0)", SONG, MEMBER);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title,published_at) VALUES(?,?,?,'OFFICIAL_COVER','PUBLIC','Song',?)",
        VIDEO,
        SONG,
        YT,
        java.sql.Timestamp.from(NOW.minusSeconds(86400)));
    writer.update("UPDATE app.song_entry SET representative_video_id=? WHERE id=?", VIDEO, SONG);
    runtime = new DriverManagerDataSource(postgres.getJdbcUrl(), "stelody_app", "test-runtime");
    now = NOW;
    server = new WireMockServer(0);
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop();
  }

  SearchCheckService service(int limit) {
    var settings =
        new CollectorSettings(
            false,
            "",
            "",
            "",
            "test-key",
            URI.create(server.baseUrl()),
            Duration.ofSeconds(2),
            Duration.ofSeconds(3),
            Duration.ofSeconds(45),
            1,
            Duration.ZERO);
    return new SearchCheckService(
        runtime,
        new SearchProbe(settings),
        Clock.fixed(now, ZoneOffset.UTC),
        limit,
        3,
        Duration.ofHours(24));
  }

  void result(boolean found) {
    server.resetAll();
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .willReturn(
                okJson(
                    found
                        ? "{\"items\":[{\"id\":{\"videoId\":\"" + YT + "\"}}]}"
                        : "{\"items\":[]}")));
  }

  void tomorrow() {
    now = now.plusSeconds(86401);
  }

  String status() {
    return writer.queryForObject(
        "SELECT search_visibility FROM app.song_entry WHERE id=?", String.class, SONG);
  }

  int misses() {
    return writer.queryForObject(
        "SELECT consecutive_misses FROM app.search_visibility_check WHERE song_id=?",
        Integer.class,
        SONG);
  }

  @Test
  void threeSpacedMissesAutomaticallyMarkDifficultThenFoundRecovers() throws Exception {
    result(false);
    assertThat(service(20).check(SONG)).isEqualTo(1);
    assertThat(status()).isEqualTo("UNCHECKED");
    assertThat(misses()).isEqualTo(1);
    assertThat(service(20).check(SONG))
        .isZero(); // neither restart nor another tick repeats a check
    tomorrow();
    service(20).check(SONG);
    assertThat(status()).isEqualTo("UNCHECKED");
    tomorrow();
    service(20).check(SONG);
    assertThat(status()).isEqualTo("DIFFICULT");
    assertThat(
            writer.queryForObject(
                "SELECT recommended_search_query FROM app.song_entry WHERE id=?",
                String.class,
                SONG))
        .isEqualTo("Member Song");
    result(true);
    tomorrow();
    service(20).check(SONG);
    assertThat(status()).isEqualTo("NORMAL");
    assertThat(misses()).isZero();
    server.verify(
        getRequestedFor(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("Member Song"))
            .withQueryParam("regionCode", equalTo("KR"))
            .withoutQueryParam("channelId"));
  }

  @Test
  void errorsDoNotCountAsMissesAndQuotaStopsOtherAttempts() throws Exception {
    result(false);
    service(20).check(SONG);
    var checked =
        writer.queryForObject(
            "SELECT search_checked_at FROM app.song_entry WHERE id=?",
            java.sql.Timestamp.class,
            SONG);
    tomorrow();
    server.resetAll();
    server.stubFor(
        get(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(403)
                    .withBody("{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}")));
    service(20).check(SONG);
    assertThat(misses()).isEqualTo(1);
    assertThat(status()).isEqualTo("UNCHECKED");
    assertThat(
            writer.queryForObject(
                "SELECT search_checked_at FROM app.song_entry WHERE id=?",
                java.sql.Timestamp.class,
                SONG))
        .isEqualTo(checked);
    assertThat(
            writer.queryForObject(
                "SELECT exhausted FROM app.search_visibility_budget", Boolean.class))
        .isTrue();
  }

  @Test
  void malformedResponseNeverBecomesSearchAbsence() throws Exception {
    server.stubFor(get(anyUrl()).willReturn(okJson("{\"items\":[{\"id\":{}}]}")));
    service(20).check(SONG);
    assertThat(misses()).isZero();
    assertThat(status()).isEqualTo("UNCHECKED");
    assertThat(
            writer.queryForObject(
                "SELECT error_code FROM app.search_visibility_check", String.class))
        .isEqualTo("INVALID_SEARCH_RESPONSE");
  }

  @Test
  void changedSongDuringHttpCannotBeOverwritten() throws Exception {
    server.addMockServiceRequestListener(
        (req, res) ->
            writer.update(
                "UPDATE app.song_entry SET search_visibility='NORMAL',version=version+1 WHERE id=?",
                SONG));
    result(false);
    service(20).check(SONG);
    assertThat(status()).isEqualTo("NORMAL");
    assertThat(misses()).isZero();
  }

  @Test
  void changedQueryResetsMissStreak() throws Exception {
    result(false);
    service(20).check(SONG);
    tomorrow();
    service(20).check(SONG);
    assertThat(misses()).isEqualTo(2);
    writer.update(
        "UPDATE app.song_entry SET title='Different Song',version=version+1 WHERE id=?", SONG);
    tomorrow();
    service(20).check(SONG);
    assertThat(misses()).isEqualTo(1);
    assertThat(status()).isEqualTo("UNCHECKED");
  }

  @Test
  void hiddenSongsAndGlobalBudgetAreRespected() throws Exception {
    result(true);
    service(1).check(SONG);
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", SONG);
    tomorrow();
    assertThat(service(1).check(SONG)).isZero();
    writer.update("UPDATE app.song_entry SET visibility='PUBLISHED' WHERE id=?", SONG);
    assertThat(service(1).check(SONG)).isEqualTo(1);
    // A second song competes for the same persisted allowance, even through a new service instance.
    UUID another = new UUID(1, 2), video = new UUID(2, 2);
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type,visibility) VALUES(?,'Other','other','COVER','PUBLISHED')",
        another);
    writer.update(
        "INSERT INTO app.song_member(song_id,member_id,position) VALUES(?,?,0)", another, MEMBER);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title,published_at) VALUES(?,?,'YT000000002','OFFICIAL_COVER','PUBLIC','Other',?)",
        video,
        another,
        java.sql.Timestamp.from(NOW));
    writer.update("UPDATE app.song_entry SET representative_video_id=? WHERE id=?", video, another);
    assertThat(service(1).check(another)).isZero();
    server.verify(2, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void secondQueryCanFindFreshUploadAndEachCallConsumesQuota() throws Exception {
    writer.update(
        "UPDATE app.video SET published_at=? WHERE id=?", java.sql.Timestamp.from(NOW), VIDEO);
    result(false);
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("Song"))
            .willReturn(okJson("{\"items\":[{\"id\":{\"videoId\":\"" + YT + "\"}}]}")));
    assertThat(service(40).check(SONG)).isEqualTo(1);
    assertThat(status()).isEqualTo("NORMAL");
    assertThat(
            writer.queryForObject("SELECT calls FROM app.search_visibility_budget", Integer.class))
        .isEqualTo(2);
    server.verify(2, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void partialSearchAtDailyLimitNeverCountsAsMissAndRestartCannotSpendMore() throws Exception {
    result(false);
    assertThat(service(1).check(SONG)).isZero();
    assertThat(misses()).isZero();
    assertThat(status()).isEqualTo("UNCHECKED");
    assertThat(service(1).check(SONG)).isZero();
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
    assertThat(
            writer.queryForObject(
                "SELECT search_checked_at FROM app.song_entry WHERE id=?",
                java.sql.Timestamp.class,
                SONG))
        .isNull();
  }

  @Test
  void secondQueryErrorDoesNotTurnFirstAbsenceIntoMiss() throws Exception {
    result(false);
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("Song"))
            .willReturn(aResponse().withStatus(500)));
    assertThat(service(40).check(SONG)).isZero();
    assertThat(misses()).isZero();
    assertThat(status()).isEqualTo("UNCHECKED");
    assertThat(
            writer.queryForObject("SELECT calls FROM app.search_visibility_budget", Integer.class))
        .isEqualTo(2);
    server.verify(2, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void onlySelectedSongIsCheckedWithoutAnArtificialDailyCap() throws Exception {
    result(false);
    UUID other = new UUID(1, 9);
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type,visibility) VALUES(?,'Other','other','COVER','PUBLISHED')",
        other);
    writer.update(
        "INSERT INTO app.song_member(song_id,member_id,position) VALUES(?,?,0)", other, MEMBER);
    UUID video = new UUID(2, 9);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title,published_at) VALUES(?,?,'YT000000009','OFFICIAL_COVER','PUBLIC','Other',?)",
        video,
        other,
        java.sql.Timestamp.from(NOW));
    writer.update("UPDATE app.song_entry SET representative_video_id=? WHERE id=?", video, other);
    writer.update(
        "INSERT INTO app.search_visibility_budget(singleton,quota_day,calls) VALUES(true,?,40)",
        now.atZone(ZoneId.of("America/Los_Angeles")).toLocalDate());
    assertThat(service(0).check(SONG)).isEqualTo(1);
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.search_visibility_check WHERE song_id=?",
                Integer.class,
                other))
        .isZero();
    assertThat(
            writer.queryForObject("SELECT calls FROM app.search_visibility_budget", Integer.class))
        .isEqualTo(42);
    assertThat(service(0).check(SONG)).isZero();
    assertThat(service(0).check(other)).isEqualTo(1);
    server.verify(4, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void identicalQueriesAreRequestedOnlyOnce() throws Exception {
    writer.update("UPDATE app.video SET source_title='Member Song' WHERE id=?", VIDEO);
    result(false);
    assertThat(service(40).check(SONG)).isEqualTo(1);
    assertThat(misses()).isEqualTo(1);
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4})
  void queryUsesAllNamesUpToTwoAndStelliveFromThreeConfirmedMembers(int members) throws Exception {
    for (int i = 2; i <= members; i++) {
      UUID member = new UUID(3, i);
      writer.update(
          "INSERT INTO app.member(id,name,search_name,activity_status) VALUES(?,?,?,'ACTIVE')",
          member,
          "Member" + i,
          "member" + i);
      writer.update(
          "INSERT INTO app.song_member(song_id,member_id,position) VALUES(?,?,?)",
          SONG,
          member,
          i - 1);
    }
    UUID unconfirmed = new UUID(3, 99);
    writer.update(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES(?,'Unknown','unknown','ACTIVE')",
        unconfirmed);
    writer.update(
        "INSERT INTO app.song_member(song_id,member_id,position,confirmed) VALUES(?,?,99,false)",
        SONG,
        unconfirmed);
    result(true);
    assertThat(service(40).check(SONG)).isEqualTo(1);
    String expected =
        members >= 3 ? "스텔라이브 Song" : members == 2 ? "Member Member2 Song" : "Member Song";
    server.verify(
        1, getRequestedFor(urlPathEqualTo("/search")).withQueryParam("q", equalTo(expected)));
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
    assertThat(status()).isEqualTo("NORMAL");
  }

  @Test
  void leaderLockPreventsConcurrentCalls() throws Exception {
    result(false);
    try (var connection = runtime.getConnection();
        var statement = connection.createStatement()) {
      statement.execute("SELECT pg_advisory_lock(" + SearchCheckService.lockKey(SONG) + ")");
      assertThat(service(20).check(SONG)).isZero();
      server.verify(0, getRequestedFor(urlPathEqualTo("/search")));
      statement.execute("SELECT pg_advisory_unlock(" + SearchCheckService.lockKey(SONG) + ")");
    }
    assertThat(service(20).check(SONG)).isEqualTo(1);
  }

  @Test
  void newRepresentativeVideoStartsFreshMissStreak() throws Exception {
    result(false);
    service(20).check(SONG);
    tomorrow();
    service(20).check(SONG);
    UUID replacement = new UUID(2, 3);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title,published_at) VALUES(?,?,'YT000000003','OFFICIAL_COVER','PUBLIC','New video',?)",
        replacement,
        SONG,
        java.sql.Timestamp.from(NOW));
    writer.update(
        "UPDATE app.song_entry SET representative_video_id=? WHERE id=?", replacement, SONG);
    tomorrow();
    service(20).check(SONG);
    assertThat(misses()).isEqualTo(1);
    assertThat(status()).isEqualTo("UNCHECKED");
  }
}
