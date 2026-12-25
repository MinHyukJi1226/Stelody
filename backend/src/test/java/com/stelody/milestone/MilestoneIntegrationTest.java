package com.stelody.milestone;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.stelody.collector.config.CollectorSettings;
import com.stelody.collector.service.CollectionLock;
import com.zaxxer.hikari.*;
import java.net.URI;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "stelody.milestones.enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
class MilestoneIntegrationTest {
  static final Instant NOW = Instant.parse("2026-11-05T10:01:00Z");
  static final UUID MEMBER = new UUID(0, 1), CHANNEL = new UUID(0, 2), PUB = new UUID(0, 3);
  static final String YT_CHANNEL = "UC" + "a".repeat(22);

  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17.6-alpine").withInitScript("db/create-test-roles.sql");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", () -> "stelody_app");
    r.add("spring.datasource.password", () -> "test-runtime");
    r.add("spring.flyway.user", () -> "stelody_migrator");
    r.add("spring.flyway.password", () -> "test-migrator");
  }

  @TestConfiguration
  static class Time {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired MockMvc mvc;
  @Autowired com.stelody.statistics.service.ViewStatisticsService statistics;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate runtime;
  @Autowired MilestoneService service;
  JdbcTemplate writer;
  HikariDataSource source;
  MilestoneRepository repo;
  WireMockServer server;

  @BeforeEach
  void setup() {
    var owner =
        new DriverManagerDataSource(postgres.getJdbcUrl(), "stelody_migrator", "test-migrator");
    writer = new JdbcTemplate(owner);
    writer.execute(
        "TRUNCATE app.member,app.channel,app.song_entry,app.view_publication,app.collection_run,app.view_snapshot CASCADE");
    writer.execute("UPDATE app.view_milestone_control SET retry_after=NULL,last_error_code=NULL");
    new ResourceDatabasePopulator(new ClassPathResource("collector-grants.sql")).execute(owner);
    var cfg = new HikariConfig();
    cfg.setJdbcUrl(postgres.getJdbcUrl());
    cfg.setUsername("stelody_collector");
    cfg.setPassword("test-collector");
    cfg.setMaximumPoolSize(2);
    source = new HikariDataSource(cfg);
    repo = new MilestoneRepository(source);
    writer.update(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES(?,'member','member','ACTIVE')",
        MEMBER);
    writer.update(
        "INSERT INTO app.channel(id,youtube_id,name,channel_type,collection_enabled) VALUES(?,?,'channel','MEMBER',true)",
        CHANNEL,
        YT_CHANNEL);
    writer.execute("INSERT INTO app.catalog_state(singleton) VALUES(true) ON CONFLICT DO NOTHING");
    writer.update("INSERT INTO app.view_publication(id,published_at) VALUES(?,?)", PUB, ts(NOW));
    writer.update("UPDATE app.catalog_state SET view_publication_id=? WHERE singleton", PUB);
    writer.update(
        "INSERT INTO app.collection_run(id,logical_slot,status,attempt,started_at,finished_at,publication_id) VALUES(?,?,'SUCCEEDED',1,?,?,?)",
        UUID.randomUUID(),
        ts(NOW.truncatedTo(java.time.temporal.ChronoUnit.HOURS)),
        ts(NOW),
        ts(NOW),
        PUB);
    server = new WireMockServer(0);
    server.start();
  }

  @AfterEach
  void close() {
    server.stop();
    source.close();
  }

  static UUID song(int n) {
    return new UUID(1, n);
  }

  static UUID video(int n) {
    return new UUID(2, n);
  }

  static String youtube(int n) {
    return "YT%09d".formatted(n);
  }

  static Timestamp ts(Instant i) {
    return Timestamp.from(i);
  }

  void seed(int n) {
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type,visibility) VALUES(?,'test','test','COVER','PUBLISHED')",
        song(n));
    writer.update(
        "INSERT INTO app.song_member(song_id,member_id,position) VALUES(?,?,0)", song(n), MEMBER);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,channel_id,video_kind,availability,source_title,published_at) VALUES(?,?,?,?,'OFFICIAL_COVER','PUBLIC','test',?)",
        video(n),
        song(n),
        youtube(n),
        CHANNEL,
        ts(NOW.minusSeconds(86400)));
    writer.update(
        "UPDATE app.song_entry SET representative_video_id=? WHERE id=?", video(n), song(n));
  }

  void observe(int n, long views, Instant at) {
    repo.observe(
        new MilestoneRepository.Observation(
            video(n), youtube(n), YT_CHANNEL, views, at, null, null));
  }

  void connected(int n, int owner) {
    writer.update(
        """
        INSERT INTO app.video(id,song_id,youtube_id,channel_id,video_kind,availability,source_title,source_published_at)
        VALUES(?,?,?,?,'OFFICIAL_COVER','PUBLIC','[4K] live',?)
        """,
        video(n),
        song(owner),
        youtube(n),
        CHANNEL,
        ts(NOW.minusSeconds(3600)));
  }

  void latest(int n, long views, Instant at) {
    writer.update(
        "INSERT INTO app.published_video_view(publication_id,video_id,view_count,observed_at) VALUES(?,?,?,?)",
        PUB,
        video(n),
        views,
        ts(at));
  }

  void baseline(int n, long views, Instant at) {
    writer.update(
        "INSERT INTO app.view_snapshot(video_id,logical_slot,view_count,observed_at) VALUES(?,?,?,?)",
        video(n),
        ts(at.truncatedTo(java.time.temporal.ChronoUnit.HOURS)),
        views,
        ts(at));
  }

  long events() {
    return writer.queryForObject("SELECT count(*) FROM app.view_milestone_event", Long.class);
  }

  @Test
  void connectedVideoDetailHasItsOwnDateAndLatestCountWithoutReplacingSongFields()
      throws Exception {
    seed(1);
    connected(101, 1);
    connected(102, 1); // No observation: never borrow the representative video's count.
    latest(1, 450_000, NOW.minusSeconds(120));
    latest(101, 99_900, NOW.minusSeconds(120));
    observe(1, 450_000, NOW.minusSeconds(120));
    observe(1, 400_000, NOW); // The later correction wins over the larger published count.
    observe(101, 99_900, NOW.minusSeconds(120));
    observe(101, 100_008, NOW);

    mvc.perform(get("/api/v1/songs/by-youtube/" + youtube(101)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.youtubeId").value(youtube(1)))
        .andExpect(jsonPath("$.song.viewCount").value(400_000))
        .andExpect(jsonPath("$.song.publishedAt").value(NOW.minusSeconds(86400).toString()))
        .andExpect(jsonPath("$.representativeVideo.viewCount").value(400_000))
        .andExpect(jsonPath("$.representativeVideo.viewsObservedAt").value(NOW.toString()))
        .andExpect(jsonPath("$.selectedVideo.youtubeId").value(youtube(101)))
        .andExpect(jsonPath("$.selectedVideo.publishedAt").value(NOW.minusSeconds(3600).toString()))
        .andExpect(jsonPath("$.selectedVideo.viewCount").value(100_008))
        .andExpect(jsonPath("$.selectedVideo.viewsObservedAt").value(NOW.toString()))
        .andExpect(
            jsonPath("$.videos[?(@.youtubeId=='" + youtube(101) + "')].viewCount")
                .value(org.hamcrest.Matchers.contains(100_008)));
    mvc.perform(get("/api/v1/songs/by-youtube/" + youtube(102)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.viewCount").isEmpty())
        .andExpect(jsonPath("$.selectedVideo.viewsObservedAt").isEmpty());
    writer.update("UPDATE app.video SET embeddable=false WHERE id=?", video(101));
    mvc.perform(get("/api/v1/songs/by-youtube/" + youtube(101)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.youtubeId").value(youtube(1)))
        .andExpect(jsonPath("$.selectedVideo.viewCount").value(400_000));
  }

  @Test
  void connectedCountsIgnoreFutureExpiredAndUnavailableObservations() throws Exception {
    seed(1);
    connected(101, 1);
    latest(101, 120_000, NOW.minusSeconds(120));
    observe(101, 110_000, NOW.minusSeconds(180));
    String path = "/api/v1/songs/by-youtube/" + youtube(101);
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.viewCount").value(120_000));
    writer.update(
        "UPDATE app.published_video_view SET observed_at=? WHERE video_id=?",
        ts(NOW.plusSeconds(1)),
        video(101));
    writer.update(
        "UPDATE app.view_milestone_state SET observed_at=? WHERE video_id=?",
        ts(NOW.plusSeconds(1)),
        video(101));
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.viewCount").isEmpty())
        .andExpect(jsonPath("$.selectedVideo.viewsObservedAt").isEmpty());
    writer.update(
        "UPDATE app.published_video_view SET observed_at=? WHERE video_id=?",
        ts(NOW.minusSeconds(31L * 86400)),
        video(101));
    writer.update(
        "UPDATE app.view_milestone_state SET observed_at=?,available=false WHERE video_id=?",
        ts(NOW),
        video(101));
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.viewCount").isEmpty());
    writer.update(
        "UPDATE app.view_milestone_state SET observed_at=?,available=true WHERE video_id=?",
        ts(NOW.minusSeconds(31L * 86400)),
        video(101));
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.selectedVideo.viewCount").isEmpty());
  }

  @Test
  void connectedHistoryIsScopedToSongAndVideoAndBindsPaginationToTheSelection() throws Exception {
    seed(1);
    seed(2);
    connected(101, 1);
    observe(1, 90_000, NOW.minusSeconds(120));
    observe(1, 100_001, NOW);
    observe(101, 90_000, NOW.minusSeconds(120));
    observe(101, 350_000, NOW);
    String path = "/api/v1/songs/" + song(1) + "/milestones";
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.videoId").value(video(1).toString()))
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].target").value(100_000));
    var first =
        mvc.perform(get(path).param("youtubeId", youtube(101)).param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.videoId").value(video(101).toString()))
            .andExpect(jsonPath("$.youtubeId").value(youtube(101)))
            .andExpect(jsonPath("$.items[0].target").value(300_000))
            .andExpect(jsonPath("$.items[1].target").value(200_000))
            .andReturn();
    String cursor =
        mapper.readTree(first.getResponse().getContentAsString()).path("nextCursor").asText();
    mvc.perform(get(path).param("cursor", cursor))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MILESTONE_VIDEO_CHANGED"));
    mvc.perform(get(path).param("youtubeId", youtube(2))).andExpect(status().isNotFound());
    for (String invalid : List.of("", "bad", "x".repeat(12)))
      mvc.perform(get(path).param("youtubeId", invalid))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_MILESTONE_QUERY"));
    connected(102, 1);
    writer.update(
        "UPDATE app.song_entry SET representative_video_id=? WHERE id=?", video(102), song(1));
    mvc.perform(get(path).param("youtubeId", youtube(101)).param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].target").value(100_000));
    mvc.perform(get(path).param("youtubeId", youtube(102)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty());
    writer.update("UPDATE app.video SET availability='PRIVATE' WHERE id=?", video(101));
    mvc.perform(get(path).param("youtubeId", youtube(101))).andExpect(status().isNotFound());
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", song(1));
    mvc.perform(get(path).param("youtubeId", youtube(102))).andExpect(status().isNotFound());
  }

  @Test
  void allConnectedPublicVideosParticipateInDetectionWithoutDuplicatingHomepageSongs() {
    seed(1);
    seed(2);
    connected(101, 1);
    connected(102, 1);
    connected(103, 1);
    connected(104, 1);
    writer.update("UPDATE app.video SET availability='PRIVATE' WHERE id=?", video(103));
    writer.update("UPDATE app.video SET source_published_at=NULL WHERE id=?", video(104));
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", song(2));
    latest(1, 20_000, NOW.minusSeconds(3600));
    for (int n : List.of(2, 101, 102, 103, 104)) latest(n, 99_900, NOW.minusSeconds(3600));
    var observations = repo.published(NOW);
    assertThat(observations)
        .extracting(MilestoneRepository.Observation::videoId)
        .containsExactlyInAnyOrder(video(1), video(101), video(102));
    observations.forEach(repo::observe);
    assertThat(events()).isZero(); // Activation establishes each video's baseline.
    assertThat(repo.due(NOW))
        .extracting(MilestoneRepository.Target::videoId)
        .containsExactlyInAnyOrder(video(101), video(102));
    observe(101, 100_001, NOW);
    observe(101, 100_001, NOW); // Replay stays idempotent.
    assertThat(events()).isEqualTo(1);
    assertThat(service.feed().achievements())
        .isEmpty(); // Homepage still represents each song once.
    writer.update("UPDATE app.video SET availability='PRIVATE' WHERE id=?", video(102));
    assertThat(repo.due(NOW)).isEmpty();
    observe(102, 100_001, NOW);
    assertThat(events()).isEqualTo(1);
  }

  @Test
  void baselineReplayCorrectionAndRestartDoNotInventDuplicateAchievements() {
    seed(1);
    observe(1, 199_999, NOW.minusSeconds(120));
    assertThat(events()).isZero();
    observe(1, 200_001, NOW.minusSeconds(60));
    assertThat(events()).isEqualTo(1);
    observe(1, 999_999, NOW.minusSeconds(120));
    assertThat(events()).isEqualTo(1);
    observe(1, 199_990, NOW.minusSeconds(30));
    assertThat(service.feed().approaching()).isEmpty();
    new MilestoneRepository(source)
        .observe(
            new MilestoneRepository.Observation(
                video(1), youtube(1), YT_CHANNEL, 200_010, NOW, null, null));
    assertThat(events()).isEqualTo(1);
    assertThat(service.feed().achievements()).hasSize(1);
  }

  @Test
  void homepageUsesLatestCountsAndHidesUnusableSongs() throws Exception {
    seed(1);
    latest(1, 94_000, NOW.minusSeconds(3600));
    observe(1, 95_000, NOW);
    mvc.perform(get("/api/v1/songs/milestones"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.status").value("READY"))
        .andExpect(jsonPath("$.approaching[0].viewCount").value(95_000))
        .andExpect(jsonPath("$.approaching[0].target").value(100_000))
        .andExpect(jsonPath("$.approaching[0].song.viewCount").value(95_000));
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", song(1));
    assertThat(service.feed().approaching()).isEmpty();
    writer.update("UPDATE app.song_entry SET visibility='PUBLISHED' WHERE id=?", song(1));
    writer.update("UPDATE app.channel SET collection_enabled=false WHERE id=?", CHANNEL);
    assertThat(service.feed().approaching()).hasSize(1);
    writer.update("UPDATE app.channel SET collection_enabled=true WHERE id=?", CHANNEL);
    repo.unavailable(
        new MilestoneRepository.Target(video(1), youtube(1), YT_CHANNEL), NOW.plusSeconds(1));
    assertThat(service.feed().approaching()).isEmpty();
  }

  @Test
  void snapshotImporterOnlyUsesCompletedPublicationsAndKeepsPredictionBaseline() {
    seed(1);
    latest(1, 99_000, NOW);
    baseline(1, 95_000, NOW.minusSeconds(3600));
    var o = repo.published(NOW).getFirst();
    assertThat(o.previousViews()).isEqualTo(95_000);
    repo.observe(o);
    assertThat(repo.due(NOW)).isEmpty();
    assertThat(repo.due(NOW.plusSeconds(600))).hasSize(1);
    writer.execute("UPDATE app.collection_run SET status='FAILED'");
    assertThat(repo.published(NOW)).isEmpty();
  }

  @Test
  void historyKeepsAllCrossedStepsForThirtySixMonthsWhileHomepageUsesTwentyFourHours() {
    seed(1);
    observe(1, 90_000, NOW.minusSeconds(200));
    observe(1, 2_000_000, NOW.minusSeconds(100));
    assertThat(events()).isEqualTo(20);
    assertThat(service.feed().achievements())
        .extracting(MilestoneDtos.Achievement::target)
        .containsExactly(2_000_000L);
    writer.execute("UPDATE app.view_milestone_event SET detected_at=detected_at-interval '2 days'");
    assertThat(service.feed().achievements()).isEmpty();
    writer.execute(
        "UPDATE app.view_milestone_state SET observed_at=observed_at-interval '31 days'");
    repo.cleanup(NOW);
    observe(1, 3_000_000, NOW);
    assertThat(events()).isEqualTo(20); // Rebaseline does not invent new historical steps.
    writer.execute(
        "UPDATE app.view_milestone_event SET detected_at=detected_at-interval '37 months'");
    repo.cleanup(NOW);
    assertThat(events()).isZero();
  }

  @Test
  void achievementFeedKeepsLatestPerSongBeforeApplyingTheLimit() {
    for (int n = 1; n <= 11; n++) {
      seed(n);
      observe(n, 90_000, NOW.minusSeconds(200));
      observe(n, 100_000, NOW.minusSeconds(100 - n));
    }
    observe(1, 200_000, NOW.minusSeconds(10));
    observe(1, 400_000, NOW);

    var achievements = service.feed().achievements();
    assertThat(achievements)
        .extracting(achievement -> achievement.song().id())
        .containsExactly(
            song(1), song(11), song(10), song(9), song(8), song(7), song(6), song(5), song(4),
            song(3));
    assertThat(achievements.getFirst().target()).isEqualTo(400_000);
    assertThat(achievements.getFirst().detectedAt()).isEqualTo(NOW);
  }

  @Test
  void songHistoryPagesAllStepsWithoutInventingDatesOrExposingOtherSongs() throws Exception {
    seed(1);
    seed(2);
    observe(1, 90_000, NOW.minusSeconds(200));
    observe(1, 350_000, NOW.minusSeconds(100));
    observe(2, 90_000, NOW.minusSeconds(200));
    observe(2, 500_000, NOW.minusSeconds(100));
    var result =
        mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones").param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.retentionMonths").value(36))
            .andExpect(jsonPath("$.items[0].target").value(300_000))
            .andExpect(jsonPath("$.items[1].target").value(200_000))
            .andExpect(jsonPath("$.items[0].detectedAt").value(NOW.minusSeconds(100).toString()))
            .andExpect(jsonPath("$.hasNext").value(true))
            .andReturn();
    String cursor =
        mapper.readTree(result.getResponse().getContentAsString()).path("nextCursor").asText();
    mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones").param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].target").value(100_000))
        .andExpect(jsonPath("$.hasNext").value(false))
        .andExpect(jsonPath("$.nextCursor").isEmpty());
    mvc.perform(get("/api/v1/songs/" + song(2) + "/milestones").param("cursor", cursor))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_MILESTONE_QUERY"));
    UUID replacement = UUID.randomUUID();
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title,published_at) VALUES(?,?,'HistoryNew1','OFFICIAL_COVER','PUBLIC','test',?)",
        replacement,
        song(1),
        ts(NOW.minusSeconds(86400)));
    writer.update(
        "UPDATE app.song_entry SET representative_video_id=? WHERE id=?", replacement, song(1));
    mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones").param("cursor", cursor))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MILESTONE_VIDEO_CHANGED"));
  }

  @Test
  void historyFiltersExpiredAndFutureEventsEvenBeforeCleanupAndKeepsBoundary() throws Exception {
    seed(1);
    var cutoff = MilestonePolicy.historyCutoff(NOW);
    writer.update(
        "INSERT INTO app.view_milestone_event(video_id,target,detected_at) VALUES(?,100000,?),(?,200000,?),(?,300000,?)",
        video(1),
        ts(cutoff.minusSeconds(1)),
        video(1),
        ts(cutoff),
        video(1),
        ts(NOW.plusSeconds(1)));
    mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].target").value(200_000));
    repo.cleanup(NOW);
    assertThat(events()).isEqualTo(2);
  }

  @Test
  void historyEmptyAndInvalidAndHiddenAreDifferentResults() throws Exception {
    seed(1);
    observe(1, 1_000_000, NOW); // First observation is a baseline, not a million-view event.
    mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty());
    for (String size : List.of("0", "101", "text"))
      mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones").param("size", size))
          .andExpect(status().isBadRequest());
    for (String cursor : List.of("", "bad-cursor", "x".repeat(257)))
      mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones").param("cursor", cursor))
          .andExpect(status().isBadRequest());
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", song(1));
    mvc.perform(get("/api/v1/songs/" + song(1) + "/milestones")).andExpect(status().isNotFound());
  }

  @Test
  void slowFlatOrDecliningCountsBackOffInsteadOfPollingEachMinute() {
    seed(1);
    var at = NOW.minusSeconds(60);
    repo.observe(
        new MilestoneRepository.Observation(
            video(1), youtube(1), YT_CHANNEL, 99_900, at, 95_000L, at.minusSeconds(3600)));
    assertThat(repo.due(NOW)).hasSize(1);
    repo.observe(
        new MilestoneRepository.Observation(
            video(1), youtube(1), YT_CHANNEL, 99_900, NOW, 95_000L, NOW.minusSeconds(3600)));
    assertThat(repo.due(NOW.plusSeconds(60))).isEmpty();
    assertThat(repo.due(NOW.plusSeconds(600))).hasSize(1);
    observe(1, 99_900, NOW.plusSeconds(600));
    assertThat(repo.due(NOW.plusSeconds(1200))).isEmpty();
    assertThat(repo.due(NOW.plusSeconds(4200))).hasSize(1);
  }

  @Test
  void runtimeCannotWriteStateAndCollectorCannotReadAccounts() {
    assertThatThrownBy(() -> runtime.execute("DELETE FROM app.view_milestone_state"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(() -> new JdbcTemplate(source).execute("SELECT * FROM app.app_user"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
  }

  MilestoneWorker worker() {
    return worker(NOW);
  }

  MilestoneWorker worker(Instant time) {
    var settings =
        new CollectorSettings(
            true,
            postgres.getJdbcUrl(),
            "stelody_collector",
            "test-collector",
            "test-key",
            URI.create(server.baseUrl() + "/youtube/v3"),
            Duration.ofSeconds(2),
            Duration.ofSeconds(2),
            Duration.ofMinutes(1),
            1,
            Duration.ZERO);
    return new MilestoneWorker(source, settings, Clock.fixed(time, ZoneOffset.UTC), d -> {});
  }

  String response(long count, String channel) {
    return mapper.writeValueAsString(
        Map.of(
            "kind",
            "youtube#videoListResponse",
            "items",
            List.of(
                Map.of(
                    "id",
                    youtube(1),
                    "snippet",
                    Map.of(
                        "channelId",
                        channel,
                        "title",
                        "test",
                        "publishedAt",
                        "2026-11-01T00:00:00Z"),
                    "contentDetails",
                    Map.of("duration", "PT2M"),
                    "status",
                    Map.of("privacyStatus", "public", "embeddable", true),
                    "statistics",
                    Map.of("viewCount", Long.toString(count))))));
  }

  void dueSong() {
    seed(1);
    observe(1, 99_900, NOW.minusSeconds(3600));
  }

  @Test
  void workerPollsOnlyDueSongsAndDoesNotModifyHourlyPublication() {
    dueSong();
    server.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/youtube/v3/videos"))
            .willReturn(okJson(response(100_001, YT_CHANNEL))));
    worker().tick();
    assertThat(events()).isEqualTo(1);
    assertThat(
            writer.queryForObject("SELECT view_publication_id FROM app.catalog_state", UUID.class))
        .isEqualTo(PUB);
    worker().tick();
    server.verify(1, getRequestedFor(urlPathEqualTo("/youtube/v3/videos")));
  }

  @Test
  void unlinkedAndExternalVideosParticipateInImportPollingAndNews() {
    seed(1);
    seed(2);
    writer.update(
        "UPDATE app.channel SET collection_enabled=false,channel_type='EXTERNAL' WHERE id=?",
        CHANNEL);
    writer.update("UPDATE app.video SET channel_id=NULL WHERE id=?", video(1));
    latest(1, 99_900, NOW.minusSeconds(3600));
    latest(2, 99_900, NOW.minusSeconds(3600));
    var observations = repo.published(NOW);
    assertThat(observations).hasSize(2);
    observations.forEach(repo::observe);
    assertThat(service.feed().approaching()).hasSize(2);
    assertThat(repo.due(NOW)).hasSize(2);
    server.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(okJson(response(100_001, YT_CHANNEL))));
    worker().tick();
    assertThat(service.feed().achievements())
        .extracting(e -> e.song().id())
        .containsExactly(song(1));
    assertThat(
            writer.queryForObject(
                "SELECT channel_id FROM app.video WHERE id=?", UUID.class, video(1)))
        .isNull();
  }

  @Test
  void extraObservationUpdatesDetailChartAndNewsWithoutChangingListPublication() throws Exception {
    seed(1);
    latest(1, 399_083, NOW.minusSeconds(120));
    observe(1, 399_083, NOW.minusSeconds(120));
    observe(1, 400_821, NOW);
    mvc.perform(get("/api/v1/songs/" + song(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(400821))
        .andExpect(jsonPath("$.song.viewsObservedAt").value(NOW.toString()));
    mvc.perform(get("/api/v1/songs/by-youtube/" + youtube(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(400821));
    assertThat(statistics.views(song(1), 7).latestViewCount()).isEqualTo(400_821);
    assertThat(statistics.views(song(1), 7).points().get(6).viewCount()).isEqualTo(400_821);
    assertThat(service.feed().achievements().getFirst().song().viewCount()).isEqualTo(400_821);
    mvc.perform(get("/api/v1/songs/milestones"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.achievements[0].target").value(400_000))
        .andExpect(jsonPath("$.achievements[0].song.viewCount").value(400_821));
    assertThat(
            writer.queryForObject(
                "SELECT view_count FROM app.published_video_view WHERE video_id=?",
                Long.class,
                video(1)))
        .isEqualTo(399_083);
    mvc.perform(get("/api/v1/songs?sort=VIEWS"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].viewCount").value(399_083));
    // Existing adaptive observations from before this deployment are readable too.
    writer.execute("DELETE FROM app.daily_video_view");
    assertThat(statistics.views(song(1), 7).points().get(6).viewCount()).isEqualTo(400_821);
  }

  @Test
  void latestDisplayUsesObservationTimeAndPreservesDailyHistoryAcrossKstMidnight()
      throws Exception {
    seed(1);
    latest(1, 450_000, NOW.minusSeconds(60));
    observe(1, 500_000, NOW.minusSeconds(86400));
    observe(1, 450_001, Instant.parse("2026-11-04T15:00:00Z")); // KST midnight.
    observe(1, 400_000, NOW); // A real later correction must not be replaced by max(count).
    observe(1, 900_000, NOW.minusSeconds(30)); // Replay cannot roll back newer state or daily data.
    mvc.perform(get("/api/v1/songs/" + song(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(400000));
    assertThat(statistics.views(song(1), 7).points().get(5).viewCount()).isEqualTo(500_000);
    assertThat(statistics.views(song(1), 7).points().get(6).viewCount()).isEqualTo(400_000);
    writer.update("UPDATE app.view_milestone_state SET observed_at=?", ts(NOW.plusSeconds(60)));
    mvc.perform(get("/api/v1/songs/" + song(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(450000));
    writer.update(
        "UPDATE app.view_milestone_state SET observed_at=?", ts(NOW.minusSeconds(31L * 86400)));
    mvc.perform(get("/api/v1/songs/" + song(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(450000));
    writer.update("UPDATE app.view_milestone_state SET observed_at=?,available=false", ts(NOW));
    mvc.perform(get("/api/v1/songs/" + song(1)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.song.viewCount").value(450000));
  }

  @Test
  void sharedLockBlocksExtraPollingAndQuotaFailureHasPersistentCooldown() throws Exception {
    dueSong();
    try (var lock = CollectionLock.acquire(source)) {
      assertThat(lock).isNotNull();
      worker().tick();
      server.verify(0, anyRequestedFor(anyUrl()));
    }
    server.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(403)
                    .withBody("{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}")));
    worker().tick();
    worker().tick();
    server.verify(1, getRequestedFor(anyUrl()));
    assertThat(events()).isZero();
    assertThat(repo.due(NOW)).isEmpty();
  }

  @Test
  void unavailableOrMissingCountsHideNewsWithoutAdvancingTheCountObservation() {
    dueSong();
    server.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(okJson("{\"kind\":\"youtube#videoListResponse\",\"items\":[]}")));
    worker().tick();
    assertThat(events()).isZero();
    assertThat(service.feed().approaching()).isEmpty();
    assertThat(
            writer
                .queryForObject("SELECT observed_at FROM app.view_milestone_state", Timestamp.class)
                .toInstant())
        .isEqualTo(NOW.minusSeconds(3600));
  }

  @Test
  void onlyFiftyDueVideosAreSelectedAndServicedVideosYieldToTheRest() {
    for (int n = 1; n <= 51; n++) {
      seed(n);
      observe(n, 99_900, NOW.minusSeconds(3600));
    }
    var first = repo.due(NOW);
    assertThat(first).hasSize(50);
    for (var t : first) repo.observe(repo.polled(t, 100_001, NOW));
    assertThat(repo.due(NOW)).hasSize(1);
    assertThat(repo.due(NOW).getFirst().videoId())
        .isNotIn(first.stream().map(MilestoneRepository.Target::videoId).toList());
  }

  @Test
  void firstMinuteOfTheHourIsReservedForTheRegularCollector() {
    dueSong();
    worker(NOW.minusSeconds(60)).tick();
    server.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void changedIdentityOrPublicationAfterSelectionCannotCreateNews() {
    dueSong();
    var observation =
        repo.polled(new MilestoneRepository.Target(video(1), youtube(1), YT_CHANNEL), 100_001, NOW);
    writer.update("UPDATE app.video SET youtube_id='changed1234' WHERE id=?", video(1));
    repo.observe(observation);
    assertThat(events()).isZero();
    writer.update("UPDATE app.video SET youtube_id=? WHERE id=?", youtube(1), video(1));
    writer.update("UPDATE app.song_entry SET visibility='HIDDEN' WHERE id=?", song(1));
    repo.observe(observation);
    assertThat(events()).isZero();
  }

  @Test
  void malformedChannelCannotCreateAchievements() {
    dueSong();
    server.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(okJson(response(100_001, "UC" + "b".repeat(22)))));
    worker().tick();
    assertThat(events()).isZero();
    assertThat(repo.due(NOW)).isEmpty();
  }
}
