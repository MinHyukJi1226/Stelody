package com.stelody.collector;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.stelody.collector.config.CollectorSettings;
import com.stelody.collector.config.DiscoveryOptions;
import com.stelody.collector.domain.RuleConfiguration;
import com.stelody.collector.repository.DiscoveryRepository;
import com.stelody.collector.service.CollectionLock;
import com.stelody.collector.service.DiscoveryCollector;
import com.zaxxer.hikari.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
class DiscoveryCollectorIntegrationTest {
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

  static final UUID CHANNEL = new UUID(0, 1);
  static final String YTCHANNEL = "UC" + "a".repeat(22), UPLOADS = "UU" + "a".repeat(22);
  static final Instant NOW = Instant.parse("2026-10-01T00:00:00Z");
  @Autowired ObjectMapper mapper;
  @Autowired com.stelody.admin.service.CatalogManagementService catalogManagement;
  @Autowired org.springframework.test.web.servlet.MockMvc mvc;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient runtimeJdbc;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired com.stelody.review.service.ReviewOriginalService originals;
  @Autowired com.stelody.admin.repository.CatalogAdminQueries adminQueries;
  JdbcTemplate writer, collector;
  HikariDataSource source;
  WireMockServer server;
  com.stelody.collector.push.YouTubePushSubscriptions pushSubscriptions;

  @BeforeEach
  void setup() {
    var owner =
        new DriverManagerDataSource(postgres.getJdbcUrl(), "stelody_migrator", "test-migrator");
    writer = new JdbcTemplate(owner);
    writer.execute(
        "TRUNCATE app.member,app.channel,app.song_entry,app.discovery_run,app.view_publication CASCADE");
    writer.execute("UPDATE app.collection_control SET owner_token=NULL");
    writer.execute(
        "INSERT INTO app.catalog_state(singleton) VALUES(true) ON CONFLICT(singleton) DO NOTHING");
    writer.execute("UPDATE app.cover_publication_control SET enabled=false,version=0");
    writer.update(
        "UPDATE app.collection_rule SET version=0,configuration=CAST(? AS jsonb)",
        mapper.writeValueAsString(RuleConfiguration.defaults()));
    new ResourceDatabasePopulator(
            new ClassPathResource("collector-grants.sql"),
            new ClassPathResource("discovery-grants.sql"),
            new ClassPathResource("collection-rule-grants.sql"),
            new ClassPathResource("cover-publication-grants.sql"))
        .execute(owner);
    writer.update(
        "INSERT INTO app.channel(id,youtube_id,name,channel_type,collection_enabled) VALUES(?,?,'test','GROUP',true)",
        CHANNEL,
        YTCHANNEL);
    var c = new HikariConfig();
    c.setJdbcUrl(postgres.getJdbcUrl());
    c.setUsername("stelody_collector");
    c.setPassword("test-collector");
    c.setMaximumPoolSize(2);
    c.setMinimumIdle(0);
    source = new HikariDataSource(c);
    collector = new JdbcTemplate(source);
    server = new WireMockServer(0);
    server.start();
    server.stubFor(
        get(urlPathEqualTo("/channels"))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of(
                            "kind",
                            "youtube#channelListResponse",
                            "items",
                            List.of(
                                Map.of(
                                    "id",
                                    YTCHANNEL,
                                    "contentDetails",
                                    Map.of("relatedPlaylists", Map.of("uploads", UPLOADS)))))))));
  }

  @AfterEach
  void stop() {
    if (pushSubscriptions != null) pushSubscriptions.close();
    server.stop();
    source.close();
  }

  String yt(int n) {
    return "YT%09d".formatted(n);
  }

  void page(String token, String next, int... numbers) {
    var items = new ArrayList<Object>();
    for (int n : numbers)
      items.add(
          Map.of(
              "snippet",
              Map.of(
                  "playlistId",
                  UPLOADS,
                  "channelId",
                  YTCHANNEL,
                  "resourceId",
                  Map.of("kind", "youtube#video", "videoId", yt(n))),
              "contentDetails",
              Map.of("videoId", yt(n))));
    var body = new HashMap<String, Object>();
    body.put("kind", "youtube#playlistItemListResponse");
    body.put("items", items);
    if (next != null) body.put("nextPageToken", next);
    server.stubFor(
        get(urlPathEqualTo("/playlistItems"))
            .withQueryParam("pageToken", token == null ? absent() : equalTo(token))
            .willReturn(okJson(mapper.writeValueAsString(body))));
  }

  void videos(int... numbers) {
    videosFor(YTCHANNEL, "PUBLIC", numbers);
  }

  void videosFor(String channel, String availability, int... numbers) {
    var items = new ArrayList<Object>();
    for (int n : numbers)
      items.add(
          Map.of(
              "id",
              yt(n),
              "snippet",
              Map.of(
                  "channelId",
                  channel,
                  "title",
                  "Test Cover " + n,
                  "publishedAt",
                  "2026-09-01T00:00:00Z"),
              "status",
              Map.of("privacyStatus", availability.toLowerCase(), "embeddable", true),
              "contentDetails",
              Map.of("duration", "PT3M")));
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam(
                "id", equalTo(String.join(",", Arrays.stream(numbers).mapToObj(this::yt).toList())))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of("kind", "youtube#videoListResponse", "items", items)))));
  }

  CollectorSettings settings() {
    return new CollectorSettings(
        true,
        postgres.getJdbcUrl(),
        "stelody_collector",
        "test-collector",
        "test-key",
        URI.create(server.baseUrl()),
        Duration.ofSeconds(1),
        Duration.ofSeconds(1),
        Duration.ofSeconds(20),
        3,
        Duration.ZERO);
  }

  com.stelody.collector.service.VideoCollector.Result run(
      Instant now, boolean backfill, int pages) {
    return new DiscoveryCollector(
            source,
            settings(),
            new DiscoveryOptions(true, backfill ? CHANNEL : null, backfill, pages),
            Clock.fixed(now, ZoneOffset.UTC),
            d -> {})
        .collect();
  }

  long count(String table) {
    return writer.queryForObject("SELECT count(*) FROM app." + table, Long.class);
  }

  @Test
  void multiMemberFunctionRejectsBadVersionsAndDuplicateIdsAndCannotBeCalledByRuntime() {
    enableAuto();
    writer.execute(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES('00000000-0000-0000-0000-000000000011','유즈하 리코','유즈하 리코','ACTIVE')");
    page(null, null, 1);
    clearCovers("ERROR / 아오쿠모 린 & 유즈하 리코 cover", "none", "PT3M55S", "2026-09-01T00:00:00Z", 1);
    autoRun(NOW, false, true, false);
    var token = UUID.randomUUID();
    writer.update("UPDATE app.collection_control SET owner_token=?", token);
    String call =
        "SELECT app.publish_member_cover(id,source_observed_at,CAST(? AS jsonb),'ERROR','error',true,?,false) FROM app.review_item";
    String valid =
        "[{\"id\":\"00000000-0000-0000-0000-000000000010\",\"version\":0},{\"id\":\"00000000-0000-0000-0000-000000000011\",\"version\":0}]";
    for (String invalid :
        List.of(
            valid.replace("\"version\":0", "\"version\":999"),
            valid.replace("000000000011", "000000000010"))) {
      writer.execute("UPDATE app.review_item SET decision_reason='EXPLICIT_MEMBER_COVER_CREDIT'");
      assertThat(collector.queryForObject(call, UUID.class, invalid, token)).isNull();
      assertThat(count("song_entry")).isZero();
      assertThat(count("song_member")).isZero();
    }
    assertThatThrownBy(
            () ->
                runtimeJdbc
                    .sql(
                        "SELECT app.publish_member_cover(NULL,now(),'[]'::jsonb,'x','x',true,NULL,false)")
                    .query(UUID.class)
                    .single())
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    writer.execute("UPDATE app.review_item SET decision_reason='EXPLICIT_MEMBER_COVER_CREDIT'");
    assertThat(collector.queryForObject(call, UUID.class, valid, token)).isNotNull();
    assertThat(collector.queryForObject(call, UUID.class, valid, token)).isNull();
    assertThat(count("song_entry")).isEqualTo(1);
    assertThat(count("song_member")).isEqualTo(2);
  }

  @Test
  void missingUploadsPlaylistDoesNotBlockLaterChannelsOrHideFailure() {
    enableAuto();
    String bad = "UC" + "b".repeat(22), badUploads = "UU" + "b".repeat(22);
    writer.update(
        "INSERT INTO app.channel(id,youtube_id,name,channel_type,collection_enabled) VALUES(?,?,'unavailable Topic','GROUP',true)",
        new UUID(0, 0),
        bad);
    server.stubFor(
        get(urlPathEqualTo("/channels"))
            .withQueryParam("id", equalTo(bad))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of(
                            "kind",
                            "youtube#channelListResponse",
                            "items",
                            List.of(
                                Map.of(
                                    "id",
                                    bad,
                                    "contentDetails",
                                    Map.of(
                                        "relatedPlaylists", Map.of("uploads", badUploads)))))))));
    page(null, null, 1);
    server.stubFor(
        get(urlPathEqualTo("/playlistItems"))
            .atPriority(1)
            .withQueryParam("playlistId", equalTo(badUploads))
            .willReturn(aResponse().withStatus(404)));
    clearCovers("ERROR [niki] / 아오쿠모 린 Cover", "none", "PT3M55S", "2026-09-01T00:00:00Z", 1);
    var result = autoRun(NOW, true, true, false);
    assertThat(result.status()).isEqualTo("FAILED");
    assertThat(result.code()).isEqualTo("API_HTTP_404");
    assertThat(count("song_entry")).isEqualTo(1);
    assertThat(writer.queryForObject("SELECT title FROM app.song_entry", String.class))
        .isEqualTo("ERROR [niki]");
    assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
        .isEqualTo("REGISTERED");
    assertThat(
            writer.queryForObject(
                "SELECT last_scanned_at FROM app.discovery_channel_state WHERE channel_id=?",
                java.sql.Timestamp.class,
                CHANNEL))
        .isNotNull();
    assertThat(
            writer.queryForObject(
                "SELECT last_scanned_at FROM app.discovery_channel_state WHERE channel_id=?",
                java.sql.Timestamp.class,
                new UUID(0, 0)))
        .isNull();
  }

  @Test
  void knownMembersAreRegisteredTogetherForUploadsAndCompletedPremieres() {
    enableAuto();
    writer.execute(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES('00000000-0000-0000-0000-000000000011','유즈하 리코','유즈하 리코','ACTIVE')");
    writer.execute(
        "INSERT INTO app.member_alias VALUES('00000000-0000-0000-0000-000000000011','Yuzuha Riko','yuzuha riko')");
    String title = "ERROR [niki] / 아오쿠모 린 Aokumo Rin & 유즈하 리코 Yuzuha Riko cover";
    page(null, null, 1);
    clearCovers(title, "none", "PT3M55S", "2026-09-01T00:00:00Z", 1);
    assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
    observePremiere(2, title, NOW, false, false);
    observePremiere(2, title, NOW.plusSeconds(420), true, true);
    assertThat(count("song_entry")).isEqualTo(2);
    assertThat(count("song_member")).isEqualTo(4);
    assertThat(writer.queryForList("SELECT visibility FROM app.song_entry", String.class))
        .containsOnly("PUBLISHED");
    assertThat(writer.queryForList("SELECT title FROM app.song_entry", String.class))
        .containsOnly("ERROR [niki]");
    assertThat(writer.queryForList("SELECT reason FROM app.cover_auto_registration", String.class))
        .containsOnly("EXPLICIT_MEMBER_COVER_CREDIT");
    assertThat(writer.queryForList("SELECT confirmed FROM app.song_member", Boolean.class))
        .containsOnly(true);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Song / 아오쿠모 린 & External Artist cover [4K]",
        "Song cover - 아오쿠모 린 & External Artist"
      })
  void unresolvedJointCreditsRemainReviewForUploadsAndCompletedPremieres(String title) {
    enableAuto();
    page(null, null, 1);
    clearCovers(title, "none", "PT3M55S", "2026-09-01T00:00:00Z", 1);
    assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
    observePremiere(2, title, NOW, false, false);
    observePremiere(2, title, NOW.plusSeconds(420), true, true);
    assertThat(count("review_item")).isEqualTo(2);
    assertThat(writer.queryForList("SELECT review_status FROM app.review_item", String.class))
        .containsOnly("PENDING");
    assertThat(writer.queryForList("SELECT decision_reason FROM app.review_item", String.class))
        .containsExactlyInAnyOrder("PARTICIPANTS_UNCONFIRMED", "COVER_REQUIRES_PARTICIPANT_REVIEW");
    assertThat(count("song_entry")).isZero();
    assertThat(count("cover_auto_registration")).isZero();
    assertThat(count("premiere_auto_registration")).isZero();
  }

  @Test
  void scheduledMidnightScanDoesNotSkipChannelsScannedLessThanTwoHoursAgo() {
    var midnight = Instant.parse("2026-10-01T15:00:00Z");
    page(null, null, 1);
    videos(1);
    assertThat(run(midnight.minusSeconds(1800), false, 1).status()).isEqualTo("SUCCEEDED");
    page(null, null, 2, 1);
    videos(2);
    var scheduled =
        new DiscoveryCollector(
            source,
            settings(),
            new DiscoveryOptions(true, null, false, 3),
            Clock.fixed(midnight, ZoneOffset.UTC),
            d -> {});
    assertThat(
            scheduled
                .collectScheduled(
                    new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(30)),
                    midnight)
                .status())
        .isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.review_item WHERE youtube_id=?", Long.class, yt(2)))
        .isEqualTo(1);
    server.verify(2, getRequestedFor(urlPathEqualTo("/playlistItems")));
    assertThat(
            scheduled
                .collectScheduled(
                    new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(30)),
                    midnight)
                .status())
        .isEqualTo("SUCCEEDED");
    server.verify(2, getRequestedFor(urlPathEqualTo("/playlistItems")));
  }

  @Test
  void collectorFreezesRuleVersionUntilNextRun() {
    var exclude =
        new RuleConfiguration(
            List.of(),
            List.of(),
            List.of(new RuleConfiguration.Marker("cover", RuleConfiguration.Match.WORD)));
    writer.update(
        "UPDATE app.collection_rule SET configuration=CAST(? AS jsonb)",
        mapper.writeValueAsString(exclude));
    var changed = new java.util.concurrent.atomic.AtomicBoolean();
    server.addMockServiceRequestListener(
        (request, response) -> {
          if (request.getUrl().startsWith("/videos") && changed.compareAndSet(false, true))
            writer.update(
                "UPDATE app.collection_rule SET version=1,configuration=CAST(? AS jsonb)",
                mapper.writeValueAsString(new RuleConfiguration(List.of(), List.of(), List.of())));
        });
    page(null, "history", 1);
    videos(1);
    assertThat(run(NOW, false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(writer.queryForObject("SELECT rule_version FROM app.review_item", String.class))
        .isEqualTo("title-v2:0");
    assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
        .isEqualTo("EXCLUDED");
    page(null, null, 2, 1);
    videos(2);
    assertThat(run(NOW.plusSeconds(7200), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT suggested_type FROM app.review_item WHERE youtube_id=?",
                String.class,
                yt(2)))
        .isEqualTo("UNKNOWN");
    assertThat(
            writer.queryForObject(
                "SELECT rule_version FROM app.review_item WHERE youtube_id=?", String.class, yt(2)))
        .isEqualTo("title-v2:1");
  }

  @Test
  void missingRuleGrantFailsBeforeRemoteFetchAndDoesNotFallbackToDefaults() {
    writer.execute("REVOKE SELECT ON app.collection_rule FROM stelody_collector");
    assertThat(run(NOW, false, 1).status()).isEqualTo("FAILED");
    assertThat(count("review_item")).isZero();
    server.verify(0, getRequestedFor(urlPathEqualTo("/channels")));
    page(null, null, 1);
    videos(1);
    var result =
        new DiscoveryCollector(
                source,
                settings(),
                new DiscoveryOptions(false, null, false, 1),
                Clock.fixed(NOW, ZoneOffset.UTC),
                d -> {})
            .collect();
    assertThat(result.status()).isEqualTo("SUCCEEDED");
    assertThat(writer.queryForObject("SELECT decision_reason FROM app.review_item", String.class))
        .isEqualTo("CLASSIFICATION_DISABLED");
  }

  @Test
  void initialScanStoresLatestPageOnlyAndNoSongsOrParticipants() {
    page(null, "older", 3, 2);
    videos(3, 2);
    var result = run(NOW, false, 3);
    assertThat(result.status()).as(result.toString()).isEqualTo("SUCCEEDED");
    assertThat(count("review_item")).isEqualTo(2);
    assertThat(
            writer.queryForObject(
                "SELECT rule_version FROM app.discovery_run WHERE id=?",
                String.class,
                result.runId()))
        .isEqualTo("title-v2:0");
    assertThat(count("song_entry")).isZero();
    assertThat(count("song_member")).isZero();
    assertThat(
            writer.queryForObject(
                "SELECT backfill_token FROM app.discovery_channel_state", String.class))
        .isEqualTo("older");
    server.verify(1, getRequestedFor(urlPathEqualTo("/playlistItems")));
    assertThat(writer.queryForList("SELECT disposition FROM app.review_item", String.class))
        .containsOnly("REVIEW");
  }

  void first() {
    page(null, "history", 1);
    videos(1);
    var result = run(NOW, false, 1);
    assertThat(result.status()).as(result.toString()).isEqualTo("SUCCEEDED");
    server.resetRequests();
  }

  @Test
  void partialScanResumesUntilPreviousBoundaryAndKeepsFirstHead() {
    first();
    page(null, "continue", 4, 3);
    videos(4, 3);
    assertThat(run(NOW.plusSeconds(7200), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(1));
    page("continue", null, 2, 1);
    videos(2);
    assertThat(run(NOW.plusSeconds(7300), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(4));
    assertThat(count("review_item")).isEqualTo(4);
    server.verify(
        1, getRequestedFor(urlPathEqualTo("/playlistItems")).withQueryParam("pageToken", absent()));
    server.verify(
        1,
        getRequestedFor(urlPathEqualTo("/playlistItems"))
            .withQueryParam("pageToken", equalTo("continue")));
    assertThat(
            writer.queryForObject(
                "SELECT backfill_token FROM app.discovery_channel_state", String.class))
        .isEqualTo("history");
  }

  @Test
  void quotaFailureRetainsCheckpointAndNextRunRetriesOnlyFailedPage() {
    first();
    page(null, "continue", 3);
    videos(3);
    run(NOW.plusSeconds(7200), false, 1);
    server.stubFor(
        get(urlPathEqualTo("/playlistItems"))
            .withQueryParam("pageToken", equalTo("continue"))
            .willReturn(
                aResponse()
                    .withStatus(403)
                    .withBody("{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}")));
    assertThat(run(NOW.plusSeconds(7300), false, 1).status()).isEqualTo("QUOTA_EXHAUSTED");
    assertThat(
            writer.queryForObject(
                "SELECT page_token FROM app.discovery_channel_state", String.class))
        .isEqualTo("continue");
    page("continue", null, 2, 1);
    videos(2);
    assertThat(run(NOW.plusSeconds(7400), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(count("review_item")).isEqualTo(3);
  }

  @Test
  void ignoredAndRegisteredIdsAreSkippedAndNeverRecreated() {
    first();
    writer.execute(
        "UPDATE app.review_item SET review_status='IGNORED',review_note='manual ignore'");
    writer.execute(
        "INSERT INTO app.song_entry(id,title,search_title,song_type) VALUES('00000000-0000-0000-0000-000000000002','manual','manual','COVER')");
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title) VALUES('00000000-0000-0000-0000-000000000003','00000000-0000-0000-0000-000000000002',?,'OFFICIAL_COVER','PUBLIC','manual')",
        yt(2));
    page("history", null, 2, 1);
    assertThat(run(NOW.plusSeconds(7200), true, 1).status()).isEqualTo("SUCCEEDED");
    server.verify(0, getRequestedFor(urlPathEqualTo("/videos")));
    assertThat(count("review_item")).isEqualTo(1);
    assertThat(writer.queryForObject("SELECT review_note FROM app.review_item", String.class))
        .isEqualTo("manual ignore");
  }

  @Test
  void backfillContinuesWithoutChangingRecentBoundary() {
    first();
    page("history", "history2", 2);
    videos(2);
    run(NOW.plusSeconds(7200), true, 1);
    assertThat(
            writer.queryForObject(
                "SELECT backfill_token FROM app.discovery_channel_state", String.class))
        .isEqualTo("history2");
    page("history2", null, 3);
    videos(3);
    run(NOW.plusSeconds(7300), true, 1);
    assertThat(count("review_item")).isEqualTo(3);
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(1));
    assertThat(
            writer.queryForObject(
                "SELECT backfill_complete FROM app.discovery_channel_state", Boolean.class))
        .isTrue();
  }

  @Test
  void wrongVideoChannelRollsBackWholePage() {
    page(null, null, 1);
    videosFor("UC" + "b".repeat(22), "PUBLIC", 1);
    assertThat(run(NOW, false, 1).code()).isEqualTo("CHANNEL_MISMATCH");
    assertThat(count("review_item")).isZero();
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isNull();
  }

  @Test
  void invalidPageTokenRestartsSafelyWithoutLosingBoundary() {
    first();
    page(null, "expired", 3);
    videos(3);
    run(NOW.plusSeconds(7200), false, 1);
    server.stubFor(
        get(urlPathEqualTo("/playlistItems"))
            .withQueryParam("pageToken", equalTo("expired"))
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withBody("{\"error\":{\"errors\":[{\"reason\":\"invalidPageToken\"}]}}")));
    assertThat(run(NOW.plusSeconds(7300), false, 1).code()).isEqualTo("INVALID_PAGE_TOKEN");
    assertThat(
            writer.queryForObject(
                "SELECT page_token FROM app.discovery_channel_state", String.class))
        .isNull();
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(1));
    page(null, null, 3, 2, 1);
    videos(3, 2);
    assertThat(run(NOW.plusSeconds(7400), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(count("review_item")).isEqualTo(3);
  }

  @Test
  void deferredVideoIsRecheckedAfterPublicationWithoutRediscovery() {
    page(null, null, 1);
    videosFor(YTCHANNEL, "PRIVATE", 1);
    run(NOW, false, 1);
    videos(1);
    assertThat(run(NOW.plusSeconds(7201), false, 1).status()).isEqualTo("SUCCEEDED");
    assertThat(writer.queryForObject("SELECT availability FROM app.review_item", String.class))
        .isEqualTo("PUBLIC");
    assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
        .isEqualTo("REVIEW");
    assertThat(count("song_entry")).isZero();
  }

  @Test
  void disabledAndExternalChannelsCannotBeScanned() {
    writer.execute("UPDATE app.channel SET channel_type='EXTERNAL'");
    assertThat(run(NOW, true, 1).code()).isEqualTo("CHANNEL_NOT_ALLOWED");
    server.verify(0, getRequestedFor(urlPathEqualTo("/channels")));
  }

  @Test
  void sharedLockAndFencingPreventStaleDiscoveryWrites() throws Exception {
    try (var lock = CollectionLock.acquire(source)) {
      assertThat(run(NOW, false, 1).status()).isEqualTo("SKIPPED_LOCKED");
    }
    var repository = new DiscoveryRepository(source);
    UUID old = UUID.randomUUID(), current = UUID.randomUUID();
    UUID id = repository.begin(old, null, false, NOW);
    repository.begin(current, null, false, NOW);
    assertThatThrownBy(() -> repository.finish(old, id, "SUCCEEDED", null, NOW))
        .hasMessage("LOCK_LOST");
  }

  @Test
  void timeoutKeepsCompletedPageForNextInvocation() {
    first();
    page(null, "continue", 3, 2);
    videos(3, 2);
    server.stubFor(
        get(urlPathEqualTo("/playlistItems"))
            .withQueryParam("pageToken", equalTo("continue"))
            .willReturn(aResponse().withStatus(429)));
    var nanos = new java.util.concurrent.atomic.AtomicLong();
    var result =
        new DiscoveryCollector(
                source,
                settings(),
                new DiscoveryOptions(true, null, false, 3),
                Clock.fixed(NOW.plusSeconds(7201), ZoneOffset.UTC),
                d -> nanos.set(Duration.ofSeconds(21).toNanos()))
            .collect(
                new com.stelody.collector.domain.CollectionBudget(
                    Duration.ofSeconds(20), nanos::get));
    assertThat(result.status()).isEqualTo("TIMED_OUT");
    assertThat(
            writer.queryForObject(
                "SELECT page_token FROM app.discovery_channel_state", String.class))
        .isEqualTo("continue");
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(1));
    page("continue", null, 1);
    assertThat(run(NOW.plusSeconds(7202), false, 3).status()).isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(3));
  }

  @Test
  void channelDisabledDuringHttpRequestPreventsPageCommit() {
    page(null, "history", 1);
    server.stubFor(get(urlPathEqualTo("/videos")).willReturn(aResponse().withStatus(429)));
    var result =
        new DiscoveryCollector(
                source,
                settings(),
                new DiscoveryOptions(true, null, false, 1),
                Clock.fixed(NOW, ZoneOffset.UTC),
                d -> {
                  writer.execute("UPDATE app.channel SET collection_enabled=false");
                  videos(1);
                })
            .collect();
    assertThat(result.code()).isEqualTo("CHANNEL_NOT_ALLOWED");
    assertThat(writer.queryForObject("SELECT count(*) FROM app.review_item", Integer.class))
        .isZero();
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isNull();
  }

  @Test
  void collectorCannotChangeReviewDecisionsOrReadAuditAndExpirationKeepsIgnoreIdentity() {
    first();
    writer.execute("UPDATE app.review_item SET review_status='IGNORED',review_note='manual'");
    assertThatThrownBy(
            () -> collector.execute("UPDATE app.review_item SET review_status='PENDING'"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(() -> collector.queryForList("SELECT * FROM app.admin_audit"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(() -> collector.queryForList("SELECT review_note FROM app.review_item"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(
            () -> collector.execute("INSERT INTO app.review_item(review_status) VALUES('IGNORED')"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class)
        .hasRootCauseMessage("ERROR: permission denied for table review_item");
    assertThatThrownBy(
            () ->
                collector.execute(
                    "INSERT INTO app.song_entry(id,title,search_title,song_type) VALUES(gen_random_uuid(),'x','x','COVER')"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    UUID token = UUID.randomUUID();
    var repository = new DiscoveryRepository(source);
    repository.begin(token, null, false, NOW.plusSeconds(2592001));
    repository.cleanup(token, NOW.plusSeconds(2592001));
    assertThat(writer.queryForObject("SELECT source_title FROM app.review_item", String.class))
        .isNull();
    assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
        .isEqualTo("IGNORED");
    assertThat(repository.needed(List.of(yt(1)))).isEmpty();
  }

  void enableAuto() {
    writer.execute("UPDATE app.cover_publication_control SET enabled=true");
    writer.execute(
        "INSERT INTO app.member(id,name,search_name,activity_status) VALUES('00000000-0000-0000-0000-000000000010','아오쿠모 린','아오쿠모 린','GRADUATED')");
    writer.execute(
        "INSERT INTO app.member_alias VALUES('00000000-0000-0000-0000-000000000010','Aokumo Rin','aokumo rin')");
    writer.update(
        "UPDATE app.channel SET channel_type='MEMBER',member_id='00000000-0000-0000-0000-000000000010' WHERE id=?",
        CHANNEL);
  }

  void clearCovers(String title, String live, String duration, String published, int... numbers) {
    clearCovers(title, live, duration, published, Map.of(), numbers);
  }

  void clearCovers(
      String title,
      String live,
      String duration,
      String published,
      Map<String, Object> extraFields,
      int... numbers) {
    var items = new ArrayList<Object>();
    for (int n : numbers) {
      var item =
          new HashMap<String, Object>(
              Map.of(
                  "id",
                  yt(n),
                  "snippet",
                  Map.of(
                      "channelId",
                      YTCHANNEL,
                      "title",
                      title,
                      "publishedAt",
                      published,
                      "liveBroadcastContent",
                      live),
                  "status",
                  Map.of("privacyStatus", "public", "embeddable", false),
                  "contentDetails",
                  Map.of("duration", duration)));
      item.putAll(extraFields);
      items.add(item);
    }
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of("kind", "youtube#videoListResponse", "items", items)))));
  }

  void clearCovers(int... numbers) {
    clearCovers(
        "노래 / 아오쿠모 린 (Aokumo Rin) Cover", "none", "PT3M21S", "2026-09-01T00:00:00Z", numbers);
  }

  com.stelody.collector.service.VideoCollector.Result autoRun(
      Instant now, boolean policy, boolean classification, boolean backfill) {
    return new DiscoveryCollector(
            source,
            settings(),
            new DiscoveryOptions(classification, backfill ? CHANNEL : null, backfill, 1, policy),
            Clock.fixed(now, ZoneOffset.UTC),
            d -> {})
        .collect();
  }

  @Test
  void explicitSoloCreatesPublishedCoverRepresentativeConfirmedMemberAndRegistrationHistory()
      throws Exception {
    enableAuto();
    page(null, "history", 1, 2);
    clearCovers(1, 2);
    var result = autoRun(NOW, true, true, false);
    assertThat(result.status()).as(result.toString()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(2);
    assertThat(writer.queryForList("SELECT visibility FROM app.song_entry", String.class))
        .containsOnly("PUBLISHED");
    assertThat(writer.queryForList("SELECT search_visibility FROM app.song_entry", String.class))
        .containsOnly("UNCHECKED");
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.song_entry WHERE representative_video_id IS NOT NULL AND work_id IS NULL AND NOT is_special_event",
                Integer.class))
        .isEqualTo(2);
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.song_member WHERE confirmed AND member_id='00000000-0000-0000-0000-000000000010'",
                Integer.class))
        .isEqualTo(2);
    assertThat(writer.queryForList("SELECT review_status FROM app.review_item", String.class))
        .containsOnly("REGISTERED");
    assertThat(
            writer.queryForList(
                "SELECT rule_version FROM app.cover_auto_registration", String.class))
        .containsOnly("title-v2:0/member-names-v2");
    assertThat(writer.queryForList("SELECT embeddable FROM app.video", Boolean.class))
        .containsOnly(false);
    assertThat(count("work_artist")).isZero();
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/v1/songs"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                    "$.items.length()")
                .value(2))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                    "$.items[0].participants[0].activityStatus")
                .value("GRADUATED"));
    page("history", null, 1, 2);
    server.resetRequests();
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, true).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(2);
    assertThat(count("cover_auto_registration")).isEqualTo(2);
    server.verify(0, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void unregisteredParenthesizedSpellingPublishesUploadsAndCompletedPremieresOnce() {
    enableAuto();
    writer.execute("DELETE FROM app.member_alias");
    String title = "HELP!! / 아오쿠모 린 (Aokumo Rin) Cover";
    page(null, null, 1);
    clearCovers(title, "none", "PT3M9S", "2026-09-01T00:00:00Z", 1);
    assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
    observePremiere(2, title, NOW, false, false);
    observePremiere(2, title, NOW.plusSeconds(360), true, false);
    assertThat(
            writer.queryForObject(
                "SELECT review_status FROM app.review_item WHERE youtube_id=?",
                String.class,
                yt(2)))
        .isEqualTo("PENDING");
    observePremiere(2, title, NOW.plusSeconds(420), true, true);
    observePremiere(2, title, NOW.plusSeconds(480), true, true);

    assertThat(count("song_entry")).isEqualTo(2);
    assertThat(count("cover_auto_registration")).isEqualTo(1);
    assertThat(count("premiere_auto_registration")).isEqualTo(1);
    assertThat(writer.queryForList("SELECT title FROM app.song_entry", String.class))
        .containsOnly("HELP!!");
    assertThat(writer.queryForList("SELECT source_title FROM app.video", String.class))
        .containsOnly(title);
    assertThat(writer.queryForList("SELECT visibility FROM app.song_entry", String.class))
        .containsOnly("PUBLISHED");
    assertThat(writer.queryForList("SELECT review_status FROM app.review_item", String.class))
        .containsOnly("REGISTERED");
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.song_member WHERE confirmed AND member_id='00000000-0000-0000-0000-000000000010'",
                Integer.class))
        .isEqualTo(2);
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.cover_auto_registration WHERE original_lookup_after IS NOT NULL",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.premiere_auto_registration WHERE original_lookup_after IS NOT NULL",
                Integer.class))
        .isEqualTo(1);
  }

  @Test
  void collectedCoversPublishWithCleanTitleAndShareVerifiedOriginal() {
    enableAuto();
    String title = "발랄라이카 [ BALALAIKA / 9Lana ] / 아오쿠모 린 Cover";
    page(null, null, 1);
    clearCovers(title, "none", "PT3M12S", "2026-09-01T00:00:00Z", 1);
    assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
    observePremiere(2, title, NOW, false, true);
    observePremiere(2, title, NOW.plusSeconds(360), true, true);

    assertThat(writer.queryForList("SELECT title FROM app.song_entry", String.class))
        .containsExactly("발랄라이카", "발랄라이카");
    assertThat(writer.queryForList("SELECT source_title FROM app.video", String.class))
        .containsExactly(title, title);
    assertThat(writer.queryForList("SELECT visibility FROM app.song_entry", String.class))
        .containsOnly("PUBLISHED");
    assertThat(writer.queryForObject("SELECT count(work_id) FROM app.song_entry", Integer.class))
        .isZero();
    writer.execute("UPDATE app.cover_auto_registration SET original_lookup_after=now()");
    writer.execute("UPDATE app.premiere_auto_registration SET original_lookup_after=now()");

    String original = "S2Xu6_XWy4M";
    for (int n : List.of(1, 2)) {
      stubOriginalVideo(
          yt(n),
          YTCHANNEL,
          "아오쿠모 린",
          title,
          "🐰Original : 「BALALAIKA」 / 9Lana\nhttps://youtu.be/" + original);
    }
    stubOriginalVideo(original, "UC" + "z".repeat(22), "9Lana", "【MV】 「BALALAIKA」 / 9Lana", "");
    var enrichment =
        new com.stelody.review.service.AutomaticOriginalService(
            runtimeJdbc,
            new com.stelody.review.youtube.YouTubeOriginalLookup(settings()),
            originals,
            adminQueries,
            transactionManager);
    enrichment.runNext();
    enrichment.runNext();
    enrichment.runNext();

    assertThat(
            writer.queryForObject(
                "SELECT count(DISTINCT work_id) FROM app.song_entry", Integer.class))
        .isEqualTo(1);
    assertThat(
            writer.queryForList(
                """
        SELECT w.title||'/'||a.name||'/'||l.url FROM app.song_entry s
        JOIN app.musical_work w ON w.id=s.work_id JOIN app.work_artist wa ON wa.work_id=w.id
        JOIN app.artist a ON a.id=wa.artist_id JOIN app.external_link l ON l.work_id=w.id
        """,
                String.class))
        .containsExactly(
            "BALALAIKA/9Lana/https://www.youtube.com/watch?v=" + original,
            "BALALAIKA/9Lana/https://www.youtube.com/watch?v=" + original);
    assertThat(writer.queryForList("SELECT version FROM app.song_entry", Long.class))
        .containsOnly(1L);
    server.verify(0, getRequestedFor(urlPathEqualTo("/search")));
    server.verify(
        2, getRequestedFor(urlPathEqualTo("/videos")).withQueryParam("id", equalTo(original)));
  }

  @ParameterizedTest
  @ValueSource(strings = {" Covered by Aokumo Rin", " / 아오쿠모 린 Cover"})
  void coverTitleProvidesOriginalSearchEvidenceWithoutDescriptionCredits(String credit) {
    enableAuto();
    String title = "발랄라이카 [ BALALAIKA / 9Lana ]" + credit;
    page(null, null, 1);
    clearCovers(title, "none", "PT3M12S", "2026-09-01T00:00:00Z", 1);
    assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(writer.queryForObject("SELECT title FROM app.song_entry", String.class))
        .isEqualTo("발랄라이카");
    writer.execute("UPDATE app.cover_auto_registration SET original_lookup_after=now()");

    String original = "S2Xu6_XWy4M";
    stubOriginalVideo(yt(1), YTCHANNEL, "아오쿠모 린", title, "Mix: Engineer");
    stubOriginalVideo(original, "UC" + "z".repeat(22), "9Lana", "【MV】 「BALALAIKA」 / 9Lana", "");
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("BALALAIKA 9Lana original"))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of(
                            "kind",
                            "youtube#searchListResponse",
                            "items",
                            List.of(Map.of("id", Map.of("videoId", original))))))));
    new com.stelody.review.service.AutomaticOriginalService(
            runtimeJdbc,
            new com.stelody.review.youtube.YouTubeOriginalLookup(settings()),
            originals,
            adminQueries,
            transactionManager)
        .runNext();

    server.verify(
        1,
        getRequestedFor(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("BALALAIKA 9Lana original")));
    assertThat(
            writer.queryForObject(
                """
        SELECT w.title||'/'||a.name||'/'||l.url FROM app.song_entry s
        JOIN app.musical_work w ON w.id=s.work_id JOIN app.work_artist wa ON wa.work_id=w.id
        JOIN app.artist a ON a.id=wa.artist_id JOIN app.external_link l ON l.work_id=w.id
        """,
                String.class))
        .isEqualTo("BALALAIKA/9Lana/https://www.youtube.com/watch?v=" + original);
  }

  private void stubOriginalVideo(
      String id, String channelId, String channel, String title, String description) {
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam("id", equalTo(id))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of(
                            "kind",
                            "youtube#videoListResponse",
                            "items",
                            List.of(
                                Map.of(
                                    "id", id,
                                    "snippet",
                                        Map.of(
                                            "channelId",
                                            channelId,
                                            "channelTitle",
                                            channel,
                                            "title",
                                            title,
                                            "description",
                                            description),
                                    "status", Map.of("privacyStatus", "public"))))))));
  }

  @Test
  void completedBroadcastWithExplicitSoloCreditStaysPendingOnDiscoveryAndRecheck() {
    enableAuto();
    page(null, null, 1);
    clearCovers(
        "노래 / 아오쿠모 린 (Aokumo Rin) Cover",
        "none",
        "PT3M21S",
        "2026-09-01T00:00:00Z",
        Map.of(
            "liveStreamingDetails",
            Map.of(
                "actualStartTime", "2026-09-01T00:00:00Z",
                "actualEndTime", "2026-09-01T00:03:21Z")),
        1);
    for (Instant now : List.of(NOW, NOW.plusSeconds(7201))) {
      assertThat(autoRun(now, true, true, false).status()).isEqualTo("SUCCEEDED");
      assertThat(count("song_entry")).isZero();
      assertThat(count("video")).isZero();
      assertThat(count("cover_auto_registration")).isZero();
      assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
          .isEqualTo("PENDING");
      assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
          .isEqualTo("REVIEW");
      assertThat(writer.queryForObject("SELECT decision_reason FROM app.review_item", String.class))
          .isEqualTo("LIVE_BROADCAST_METADATA_PRESENT");
    }
    server.verify(2, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void stopAndPolicyAndClassificationGatesAllKeepDiscoveryWorking() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    assertThat(autoRun(NOW, false, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isZero();
    writer.execute("UPDATE app.cover_publication_control SET enabled=false");
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isZero();
    writer.execute("UPDATE app.cover_publication_control SET enabled=true");
    page(null, null, 2, 1);
    clearCovers(2);
    assertThat(autoRun(NOW.plusSeconds(14402), true, false, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("review_item")).isEqualTo(2);
    assertThat(count("song_entry")).isZero();
  }

  @Test
  void activationReobservesExistingCandidateBehindDiscoveryBoundary() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, false, false, false);
    server.resetRequests();
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(1);
    server.verify(1, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void ownerAloneOrMultipleMembersOrExternalCreditsOrShortUploadsRemainReview() {
    enableAuto();
    page(null, null, 1);
    for (String title :
        List.of(
            "Song Cover",
            "Song Live / 아오쿠모 린 Cover",
            "Song feat. Guest / 아오쿠모 린 Cover",
            "Song / Guest & 아오쿠모 린 Cover")) {
      writer.execute("TRUNCATE app.discovery_channel_state,app.review_item CASCADE");
      clearCovers(title, "none", "PT4M", "2026-09-01T00:00:00Z", 1);
      assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
      assertThat(count("song_entry")).isZero();
      assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
          .isEqualTo("PENDING");
    }
    writer.execute("TRUNCATE app.discovery_channel_state,app.review_item CASCADE");
    clearCovers("Song / 아오쿠모 린 Cover", "none", "PT30S", "2026-09-01T00:00:00Z", 1);
    autoRun(NOW, true, true, false);
    assertThat(writer.queryForObject("SELECT decision_reason FROM app.review_item", String.class))
        .isEqualTo("FULL_LENGTH_UNCONFIRMED");
    assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
        .isEqualTo("REVIEW");
    assertThat(count("song_entry")).isZero();
  }

  @Test
  void futureAndUpcomingPublicationWaitAndThenRegisterOnRecheck() {
    enableAuto();
    page(null, null, 1);
    clearCovers("Song / 아오쿠모 린 Cover", "none", "PT4M", NOW.plusSeconds(3600).toString(), 1);
    autoRun(NOW, true, true, false);
    assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
        .isEqualTo("DEFERRED");
    assertThat(count("song_entry")).isZero();
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(1);
  }

  @Test
  void explicitSoloOnGroupChannelWorksButUnmappedPersonalChannelRequiresReview() {
    enableAuto();
    writer.execute("UPDATE app.channel SET member_id=NULL");
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, true, true, false);
    assertThat(count("song_entry")).isZero();
    assertThat(writer.queryForObject("SELECT decision_reason FROM app.review_item", String.class))
        .isEqualTo("PARTICIPANT_CONFIGURATION_CHANGED");
    writer.execute("UPDATE app.channel SET channel_type='GROUP'");
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(1);
  }

  @Test
  void ignoredCandidateNeverAutoPublishesEvenAfterActivation() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, false, true, false);
    writer.execute("UPDATE app.review_item SET review_status='IGNORED',review_note='keep ignored'");
    assertThat(autoRun(NOW.plusSeconds(7201), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isZero();
    assertThat(writer.queryForObject("SELECT review_note FROM app.review_item", String.class))
        .isEqualTo("keep ignored");
  }

  @Test
  void registrationFailureRollsBackWholePageAndCheckpointThenRetrySucceeds() {
    enableAuto();
    page(null, null, 1, 2);
    clearCovers(1, 2);
    writer.execute(
        "CREATE FUNCTION app.fail_auto_registration() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'fixture failure'; END $$");
    writer.execute(
        "CREATE TRIGGER fail_auto_registration BEFORE INSERT ON app.cover_auto_registration FOR EACH ROW EXECUTE FUNCTION app.fail_auto_registration()");
    try {
      assertThat(autoRun(NOW, true, true, false).code()).isEqualTo("DATABASE_ERROR");
      for (String table :
          List.of("review_item", "video", "song_entry", "song_member", "cover_auto_registration"))
        assertThat(count(table)).isZero();
      assertThat(
              writer.queryForObject(
                  "SELECT head_video_id FROM app.discovery_channel_state", String.class))
          .isNull();
    } finally {
      writer.execute("DROP TRIGGER fail_auto_registration ON app.cover_auto_registration");
      writer.execute("DROP FUNCTION app.fail_auto_registration()");
    }
    assertThat(autoRun(NOW.plusSeconds(1), true, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(2);
  }

  @Test
  void refreshPreservesManualTitleWorkSpecialLabelParticipantsAndHiddenVisibility() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, true, true, false);
    writer.execute(
        "INSERT INTO app.musical_work(id,title,search_title) VALUES('00000000-0000-0000-0000-000000000020','manual work','manual work')");
    writer.execute(
        "UPDATE app.song_entry SET title='manual title',search_title='manual title',visibility='HIDDEN',work_id='00000000-0000-0000-0000-000000000020',is_special_event=true,special_event_label='manual label',version=9");
    writer.execute("UPDATE app.video SET published_at='2025-01-01T00:00:00Z'");
    videos(1);
    var refresh =
        new com.stelody.collector.service.VideoCollector(
                source, settings(), Clock.fixed(NOW.plusSeconds(7201), ZoneOffset.UTC), d -> {})
            .collect();
    assertThat(refresh.status()).as(refresh.toString()).isEqualTo("SUCCEEDED");
    assertThat(
            writer.queryForObject(
                "SELECT title||'/'||visibility||'/'||special_event_label FROM app.song_entry",
                String.class))
        .isEqualTo("manual title/HIDDEN/manual label");
    assertThat(writer.queryForObject("SELECT version FROM app.song_entry", Long.class))
        .isEqualTo(9);
    assertThat(writer.queryForObject("SELECT work_id FROM app.song_entry", UUID.class))
        .isEqualTo(UUID.fromString("00000000-0000-0000-0000-000000000020"));
    assertThat(writer.queryForObject("SELECT source_title FROM app.video", String.class))
        .isEqualTo("Test Cover 1");
    assertThat(writer.queryForObject("SELECT video_kind FROM app.video", String.class))
        .isEqualTo("OFFICIAL_COVER");
    assertThat(count("song_member")).isEqualTo(1);
    assertThat(count("cover_auto_registration")).isEqualTo(1);
  }

  @Test
  void publicationFunctionAndNewGrantDoNotExposePrivateDataOrBroadCatalogWrites() {
    for (String table :
        List.of(
            "app_user",
            "favorite",
            "playlist",
            "playlist_item",
            "catalog_audit",
            "cover_auto_registration"))
      assertThatThrownBy(() -> collector.queryForList("SELECT * FROM app." + table))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(() -> collector.execute("UPDATE app.song_entry SET visibility='PUBLISHED'"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    assertThatThrownBy(
            () -> collector.execute("UPDATE app.cover_publication_control SET enabled=true"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
    var web =
        new JdbcTemplate(
            new DriverManagerDataSource(postgres.getJdbcUrl(), "stelody_app", "test-runtime"));
    assertThatThrownBy(
            () ->
                web.queryForList(
                    "SELECT app.publish_discovered_cover(NULL,now(),NULL,0,'x',true,'solo-credit-v1',NULL)"))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
  }

  @Test
  void stopDuringRemoteRequestPreventsPublicationButKeepsCandidateAndCheckpoint() {
    enableAuto();
    page(null, null, 1);
    server.stubFor(get(urlPathEqualTo("/videos")).willReturn(aResponse().withStatus(429)));
    var result =
        new DiscoveryCollector(
                source,
                settings(),
                new DiscoveryOptions(true, null, false, 1, true),
                Clock.fixed(NOW, ZoneOffset.UTC),
                d -> {
                  writer.execute(
                      "UPDATE app.cover_publication_control SET enabled=false,version=version+1");
                  clearCovers(1);
                })
            .collect();
    assertThat(result.status()).as(result.toString()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isZero();
    assertThat(count("review_item")).isEqualTo(1);
    assertThat(
            writer.queryForObject(
                "SELECT head_video_id FROM app.discovery_channel_state", String.class))
        .isEqualTo(yt(1));
  }

  @Test
  void missingPublicationGrantFailsBeforeApiCallsAndPolicyDisabledStillWorks() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    writer.execute(
        "REVOKE EXECUTE ON FUNCTION app.publish_discovered_cover(UUID,TIMESTAMPTZ,UUID,BIGINT,TEXT,BOOLEAN,TEXT,UUID) FROM stelody_collector");
    assertThat(autoRun(NOW, true, true, false).code())
        .isEqualTo("COVER_PUBLICATION_GRANTS_MISSING");
    server.verify(0, getRequestedFor(urlPathEqualTo("/channels")));
    assertThat(autoRun(NOW, false, true, false).status()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isZero();
  }

  @Test
  void excludedAndUpcomingAndLiveCandidatesNeverPublish() {
    enableAuto();
    page(null, null, 1);
    for (String live : List.of("upcoming", "live", "unknown")) {
      writer.execute("TRUNCATE app.discovery_channel_state,app.review_item CASCADE");
      clearCovers("Song / 아오쿠모 린 Cover", live, "PT4M", "2026-09-01T00:00:00Z", 1);
      assertThat(autoRun(NOW, true, true, false).status()).isEqualTo("SUCCEEDED");
      assertThat(count("song_entry")).isZero();
    }
    writer.execute("TRUNCATE app.discovery_channel_state,app.review_item CASCADE");
    clearCovers("Song / 아오쿠모 린 Cover #Shorts", "none", "PT4M", "2026-09-01T00:00:00Z", 1);
    autoRun(NOW, true, true, false);
    assertThat(writer.queryForObject("SELECT disposition FROM app.review_item", String.class))
        .isEqualTo("EXCLUDED");
    assertThat(count("song_entry")).isZero();
  }

  @Test
  void concurrentDuplicatePublicationProducesOneSongAndCannotUnhideLater() throws Exception {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, false, true, false);
    writer.execute("UPDATE app.review_item SET decision_reason='EXPLICIT_SOLO_COVER_CREDIT'");
    UUID token = UUID.randomUUID();
    new DiscoveryRepository(source).begin(token, null, false, NOW);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var start = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<UUID> task =
          () -> {
            start.await();
            return collector.queryForObject(
                "SELECT app.publish_discovered_cover(id,source_observed_at,'00000000-0000-0000-0000-000000000010',0,'song',true,'solo-credit-v1',?) FROM app.review_item",
                UUID.class,
                token);
          };
      var one = pool.submit(task);
      var two = pool.submit(task);
      start.countDown();
      UUID a = one.get(5, java.util.concurrent.TimeUnit.SECONDS),
          b = two.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(a == null).isNotEqualTo(b == null);
      assertThat(count("song_entry")).isEqualTo(1);
      assertThat(count("cover_auto_registration")).isEqualTo(1);
      writer.execute("UPDATE app.song_entry SET visibility='HIDDEN',title='manual'");
      assertThat(task.call()).isNull();
      assertThat(
              writer.queryForObject(
                  "SELECT visibility||'/'||title FROM app.song_entry", String.class))
          .isEqualTo("HIDDEN/manual");
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void manualAndAutomaticRegistrationOfSameCandidateUseConsistentLocks() throws Exception {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    autoRun(NOW, false, true, false);
    writer.execute("UPDATE app.review_item SET decision_reason='EXPLICIT_SOLO_COVER_CREDIT'");
    UUID review = writer.queryForObject("SELECT id FROM app.review_item", UUID.class),
        target = UUID.randomUUID(),
        actor = UUID.randomUUID();
    writer.update(
        "INSERT INTO app.app_user(id,google_subject,email,role) VALUES(?,?,'race@example.invalid','ADMIN')",
        actor,
        actor.toString());
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type) VALUES(?,'manual draft','manual draft','COVER')",
        target);
    UUID token = UUID.randomUUID();
    new DiscoveryRepository(source).begin(token, null, false, NOW);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    var start = new java.util.concurrent.CountDownLatch(1);
    try {
      var automatic =
          pool.submit(
              () -> {
                start.await();
                return collector.queryForObject(
                    "SELECT app.publish_discovered_cover(id,source_observed_at,'00000000-0000-0000-0000-000000000010',0,'song',true,'solo-credit-v1',?) FROM app.review_item",
                    UUID.class,
                    token);
              });
      var manual =
          pool.submit(
              () -> {
                start.await();
                try {
                  catalogManagement.register(
                      review,
                      new com.stelody.admin.dto.CatalogAdminDtos.Registration(
                          0L,
                          target,
                          0L,
                          com.stelody.admin.dto.CatalogAdminDtos.VideoKind.OFFICIAL_COVER,
                          "manual race"),
                      actor);
                  return true;
                } catch (com.stelody.admin.web.AdminCatalogException e) {
                  assertThat(e.status()).isEqualTo(409);
                  return false;
                }
              });
      start.countDown();
      var autoSong = automatic.get(5, java.util.concurrent.TimeUnit.SECONDS);
      boolean manualWon = manual.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(manualWon).isEqualTo(autoSong == null);
      assertThat(count("video")).isEqualTo(1);
      assertThat(count("cover_auto_registration")).isEqualTo(manualWon ? 0 : 1);
      assertThat(count("song_entry")).isEqualTo(manualWon ? 1 : 2);
      assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
          .isEqualTo("REGISTERED");
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void discoveryRetryPreservesAutoPublicationPolicyAndCreatesCover() {
    enableAuto();
    page(null, null, 1);
    clearCovers(1);
    writer.execute(
        "REVOKE EXECUTE ON FUNCTION app.publish_discovered_cover(UUID,TIMESTAMPTZ,UUID,BIGINT,TEXT,BOOLEAN,TEXT,UUID) FROM stelody_collector");
    var failed = autoRun(NOW, true, true, false);
    assertThat(failed.code()).isEqualTo("COVER_PUBLICATION_GRANTS_MISSING");
    new ResourceDatabasePopulator(
            new ClassPathResource("cover-publication-grants.sql"),
            new ClassPathResource("collection-operations-grants.sql"))
        .execute(writer.getDataSource());
    writer.execute("TRUNCATE app.collection_retry_request");
    writer.update(
        "INSERT INTO app.collection_retry_request(id,kind,run_id,expected_attempt,created_at) VALUES(?,'DISCOVERY',?,1,?)",
        UUID.randomUUID(),
        failed.runId(),
        java.sql.Timestamp.from(NOW));
    var retried =
        new com.stelody.collector.service.CollectionRetryWorker(
                source, settings(), Clock.fixed(NOW.plusSeconds(1), ZoneOffset.UTC), d -> {})
            .collect(
                new com.stelody.collector.domain.CollectionBudget(Duration.ofMinutes(1)),
                true,
                true,
                true)
            .orElseThrow();
    assertThat(retried.status()).as(retried.toString()).isEqualTo("SUCCEEDED");
    assertThat(count("song_entry")).isEqualTo(1);
    assertThat(
            writer.queryForObject("SELECT status FROM app.collection_retry_request", String.class))
        .isEqualTo("SUCCEEDED");
  }

  org.springframework.test.web.servlet.MockMvc pushMvc(Instant now) {
    if (pushSubscriptions != null) pushSubscriptions.close();
    var settings = YouTubePushTest.settings();
    var processor =
        new com.stelody.collector.push.YouTubePushProcessor(
            source, settings(), Clock.fixed(now, ZoneOffset.UTC), true, false, d -> {});
    pushSubscriptions =
        new com.stelody.collector.push.YouTubePushSubscriptions(
            settings,
            processor::channels,
            Clock.fixed(now, ZoneOffset.UTC),
            URI.create(server.baseUrl() + "/subscribe"));
    var endpoint =
        new com.stelody.collector.push.YouTubePushEndpoint(settings, pushSubscriptions, processor);
    var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
    beans.addBean("pushEndpoint", endpoint);
    return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
            new com.stelody.collector.push.YouTubePushController(
                beans.getBeanProvider(com.stelody.collector.push.YouTubePushEndpoint.class)))
        .build();
  }

  String pushPath() {
    return "/api/v1/integrations/youtube/push/"
        + YTCHANNEL
        + "/"
        + YouTubePushTest.settings().token(YTCHANNEL);
  }

  byte[] pushBody(int number, Instant updated) {
    return YouTubePushTest.feed(YTCHANNEL, yt(number), updated);
  }

  org.springframework.test.web.servlet.ResultActions push(
      org.springframework.test.web.servlet.MockMvc client, byte[] body) throws Exception {
    return client.perform(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(pushPath())
            .contentType("application/atom+xml")
            .header(
                "X-Hub-Signature",
                YouTubePushTest.signature(YouTubePushTest.settings(), YTCHANNEL, body, "sha1"))
            .content(body));
  }

  void scheduledVideo(int number, String privacy, String title, Instant starts) {
    scheduledVideo(number, privacy, title, starts, null);
  }

  void scheduledVideo(int number, String privacy, String title, Instant starts, String thumbnail) {
    var snippet = new HashMap<String, Object>();
    snippet.put("channelId", YTCHANNEL);
    snippet.put("title", title);
    snippet.put("publishedAt", "2026-09-01T00:00:00Z");
    snippet.put("liveBroadcastContent", "upcoming");
    if (thumbnail != null) snippet.put("thumbnails", Map.of("high", Map.of("url", thumbnail)));
    var item =
        Map.of(
            "id", yt(number),
            "snippet", snippet,
            "status", Map.of("privacyStatus", privacy, "embeddable", true),
            "liveStreamingDetails", Map.of("scheduledStartTime", starts.toString()));
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam("id", equalTo(yt(number)))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of("kind", "youtube#videoListResponse", "items", List.of(item))))));
  }

  tools.jackson.databind.JsonNode upcoming() throws Exception {
    return mapper
        .readTree(
            mvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/songs/upcoming"))
                .andExpect(
                    org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                        .isOk())
                .andExpect(
                    org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "no-store"))
                .andReturn()
                .getResponse()
                .getContentAsString())
        .path("items");
  }

  void refreshSchedule(Instant now) {
    new com.stelody.collector.service.PublicScheduleRefresh(
            source, settings(), Clock.fixed(now, ZoneOffset.UTC), d -> {})
        .refresh(new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(10)));
  }

  void observePremiere(int number, String title, Instant now, boolean ended, boolean enabled) {
    var video =
        new com.stelody.collector.domain.VideoObservation(
            yt(number),
            YTCHANNEL,
            ended ? "PUBLIC" : "UNAVAILABLE",
            title,
            NOW.minusSeconds(86400),
            null,
            210L,
            true,
            100L,
            ended ? "none" : "upcoming",
            true,
            ended ? null : now.plusSeconds(120),
            ended ? now.minusSeconds(240) : null,
            ended ? now.minusSeconds(1) : null);
    var rules = new com.stelody.collector.domain.DiscoveryRules();
    new DiscoveryRepository(source, false, enabled)
        .saveNotification(
            UUID.randomUUID(),
            new DiscoveryRepository.Channel(CHANNEL, YTCHANNEL),
            Map.of(yt(number), video),
            Map.of(yt(number), rules.decide(video, true)),
            now);
  }

  @Test
  void completedPremieresPublishCoverAndOriginalOnceAndPreserveModeratorDecisions() {
    enableAuto();
    String cover = "노래 / 아오쿠모 린 Cover";
    String original = "아오쿠모 린 - 신곡 Original";
    observePremiere(1, cover, NOW, false, true);
    observePremiere(2, original, NOW, false, true);
    observePremiere(3, cover, NOW, false, true);
    writer.update("UPDATE app.review_item SET review_status='IGNORED' WHERE youtube_id=?", yt(3));
    observePremiere(1, cover, NOW.plusSeconds(360), true, true);
    observePremiere(2, original, NOW.plusSeconds(360), true, true);
    observePremiere(3, cover, NOW.plusSeconds(360), true, true);
    observePremiere(4, cover, NOW.plusSeconds(360), true, true); // no prior schedule evidence
    observePremiere(1, cover, NOW.plusSeconds(420), true, true);
    assertThat(count("song_entry")).isEqualTo(2);
    assertThat(count("premiere_auto_registration")).isEqualTo(2);
    assertThat(writer.queryForList("SELECT title FROM app.song_entry", String.class))
        .containsExactlyInAnyOrder("노래", "신곡");
    assertThat(
            writer.queryForObject(
                "SELECT count(*) FROM app.premiere_auto_registration WHERE original_lookup_after IS NOT NULL",
                Integer.class))
        .isEqualTo(1);
    assertThat(writer.queryForList("SELECT song_type FROM app.song_entry", String.class))
        .containsExactlyInAnyOrder("COVER", "ORIGINAL");
    assertThat(writer.queryForList("SELECT visibility FROM app.song_entry", String.class))
        .containsOnly("PUBLISHED");
    assertThat(
            writer.queryForObject(
                "SELECT review_status FROM app.review_item WHERE youtube_id=?",
                String.class,
                yt(3)))
        .isEqualTo("IGNORED");
  }

  @Test
  void monitorPublishesAfterEndWasAlreadyObservedByNotification() {
    enableAuto();
    String title = "노래 / 아오쿠모 린 Cover";
    observePremiere(1, title, NOW, false, false);
    observePremiere(1, title, NOW.plusSeconds(360), true, false);
    clearCovers(
        title,
        "none",
        "PT3M30S",
        "2026-09-01T00:00:00Z",
        Map.of(
            "liveStreamingDetails",
            Map.of(
                "actualStartTime",
                NOW.plusSeconds(120).toString(),
                "actualEndTime",
                NOW.plusSeconds(359).toString())),
        1);
    new com.stelody.collector.service.PublicScheduleRefresh(
            source,
            settings(),
            Clock.fixed(NOW.plusSeconds(500), ZoneOffset.UTC),
            d -> {},
            true,
            true)
        .refresh(new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(20)));
    assertThat(count("song_entry")).isEqualTo(1);
    assertThat(count("premiere_auto_registration")).isEqualTo(1);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "COVER,false",
    "COVER,true",
    "ORIGINAL,false",
    "ORIGINAL,true"
  })
  void notificationFirstSeenAfterStartIsTrackedAndPublishesOnlyAfterCompletion(
      String type, boolean alreadyEnded) throws Exception {
    enableAuto();
    writer.execute("DELETE FROM app.member_alias");
    String title =
        type.equals("COVER")
            ? "HELP!! / 아오쿠모 린 (Aokumo Rin) Cover"
            : "아오쿠모 린 (Aokumo Rin) - HELP!! Original";
    var details = new HashMap<String, Object>();
    details.put("scheduledStartTime", NOW.minusSeconds(120).toString());
    details.put("actualStartTime", NOW.minusSeconds(119).toString());
    if (alreadyEnded) details.put("actualEndTime", NOW.minusSeconds(1).toString());
    clearCovers(
        title,
        alreadyEnded ? "none" : "live",
        "PT3M9S",
        NOW.minusSeconds(119).toString(),
        Map.of("liveStreamingDetails", details),
        1);
    var processor =
        new com.stelody.collector.push.YouTubePushProcessor(
            source, settings(), Clock.fixed(NOW, ZoneOffset.UTC), true, true, d -> {});
    processor.receive(YTCHANNEL, Map.of(yt(1), NOW));
    assertThat(count("youtube_public_schedule")).isEqualTo(1);
    assertThat(upcoming()).isEmpty();
    assertThat(count("song_entry")).isZero();
    assertThat(
            writer.queryForObject(
                "SELECT actual_start_at FROM app.youtube_public_schedule",
                java.sql.Timestamp.class))
        .isEqualTo(java.sql.Timestamp.from(NOW.minusSeconds(119)));

    details.put(
        "actualEndTime", (alreadyEnded ? NOW.minusSeconds(1) : NOW.plusSeconds(30)).toString());
    clearCovers(
        title,
        "none",
        "PT3M9S",
        NOW.minusSeconds(119).toString(),
        Map.of("liveStreamingDetails", details),
        1);
    var refresh =
        new com.stelody.collector.service.PublicScheduleRefresh(
            source,
            settings(),
            Clock.fixed(NOW.plusSeconds(61), ZoneOffset.UTC),
            d -> {},
            true,
            true);
    refresh.refresh(new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(20)));
    refresh.refresh(new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(20)));

    assertThat(count("song_entry")).isEqualTo(1);
    assertThat(count("premiere_auto_registration")).isEqualTo(1);
    assertThat(writer.queryForObject("SELECT title FROM app.song_entry", String.class))
        .isEqualTo("HELP!!");
    assertThat(writer.queryForObject("SELECT song_type FROM app.song_entry", String.class))
        .isEqualTo(type);
    assertThat(writer.queryForObject("SELECT visibility FROM app.song_entry", String.class))
        .isEqualTo("PUBLISHED");
    assertThat(writer.queryForObject("SELECT source_title FROM app.video", String.class))
        .isEqualTo(title);
    assertThat(writer.queryForObject("SELECT confirmed FROM app.song_member", Boolean.class))
        .isTrue();
    assertThat(
            writer.queryForObject(
                "SELECT original_lookup_after IS NOT NULL FROM app.premiere_auto_registration",
                Boolean.class))
        .isEqualTo(type.equals("COVER"));
  }

  @Test
  void overdueUpcomingScheduleSurvivesUntilDelayedCompletion() {
    enableAuto();
    String title = "노래 / 아오쿠모 린 Cover";
    observePremiere(1, title, NOW, false, false);
    scheduledVideo(1, "public", title, NOW.plusSeconds(120));
    new com.stelody.collector.service.PublicScheduleRefresh(
            source,
            settings(),
            Clock.fixed(NOW.plusSeconds(300), ZoneOffset.UTC),
            d -> {},
            true,
            true)
        .refresh(new com.stelody.collector.domain.CollectionBudget(Duration.ofSeconds(20)));
    assertThat(count("youtube_public_schedule")).isEqualTo(1);
    assertThat(count("song_entry")).isZero();
    observePremiere(1, title, NOW.plusSeconds(600), true, true);
    assertThat(count("premiere_auto_registration")).isEqualTo(1);
    assertThat(count("song_entry")).isEqualTo(1);
  }

  @Test
  void refreshingPendingCompletedPremiereCannotExtendLifecycleRetention() {
    String title = "노래 Cover";
    observePremiere(1, title, NOW, false, false);
    Instant completion = NOW.plusSeconds(360);
    observePremiere(1, title, completion, true, false);
    Instant later = completion.plusSeconds(30L * 86400);
    observePremiere(1, title, later, true, false);
    var schedules =
        new com.stelody.schedule.PublicScheduleRepository(
            org.springframework.jdbc.core.simple.JdbcClient.create(source));
    assertThat(schedules.due(later.plusSeconds(60))).isEmpty();
    schedules.cleanup(later);
    assertThat(count("youtube_public_schedule")).isZero();
    assertThat(count("review_item")).isEqualTo(1);
    // A late notification must not recreate an expired upcoming schedule.
    scheduledVideo(2, "public", title, NOW.plusSeconds(120));
    var old =
        new com.stelody.collector.domain.VideoObservation(
            yt(2),
            YTCHANNEL,
            "UNAVAILABLE",
            title,
            NOW,
            null,
            null,
            true,
            null,
            "upcoming",
            true,
            NOW.plusSeconds(120));
    schedules.observe(CHANNEL, YTCHANNEL, old, later);
    assertThat(count("youtube_public_schedule")).isZero();
  }

  @Test
  void unclearAndDisabledPremieresRemainPendingAndUnknownSchedulesAreHidden() throws Exception {
    enableAuto();
    observePremiere(1, "잡담 예고", Instant.now(), false, true);
    assertThat(upcoming().size()).isZero();
    observePremiere(2, "노래 Cover", NOW, false, true);
    observePremiere(2, "노래 Cover", NOW.plusSeconds(360), true, true);
    observePremiere(3, "노래 / 아오쿠모 린 Cover", NOW, false, false);
    observePremiere(3, "노래 / 아오쿠모 린 Cover", NOW.plusSeconds(360), true, false);
    observePremiere(4, "노래 / 아오쿠모 린 Cover", NOW, false, true);
    writer.execute("UPDATE app.cover_publication_control SET enabled=false");
    observePremiere(4, "노래 / 아오쿠모 린 Cover", NOW.plusSeconds(360), true, true);
    assertThat(count("song_entry")).isZero();
    assertThat(writer.queryForList("SELECT review_status FROM app.review_item", String.class))
        .containsOnly("PENDING");
  }

  @Test
  void uploadNotificationAddsPublicScheduleAndRefreshHandlesReschedulingAndCancellation()
      throws Exception {
    var now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    var observed = now.minusSeconds(3600);
    var first = now.plusSeconds(7200);
    var thumbnail = "https://i.ytimg.com/vi/" + yt(1) + "/hqdefault.jpg";
    scheduledVideo(1, "public", "Scheduled video Cover", first, thumbnail);
    push(pushMvc(observed), pushBody(1, observed.minusSeconds(1)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    var list = upcoming();
    assertThat(list.size()).isEqualTo(1);
    assertThat(list.get(0).path("title").asText()).isEqualTo("Scheduled video Cover");
    assertThat(list.get(0).path("scheduledStartAt").asText()).isEqualTo(first.toString());
    assertThat(list.get(0).path("url").asText())
        .isEqualTo("https://www.youtube.com/watch?v=" + yt(1));
    assertThat(list.get(0).path("thumbnailUrl").asText()).isEqualTo(thumbnail);
    assertThat(count("song_entry")).isZero();
    server.verify(1, getRequestedFor(urlPathEqualTo("/videos")));

    var rescheduled = first.plusSeconds(3600);
    var updatedThumbnail = thumbnail + "?v=2";
    scheduledVideo(1, "public", "Updated title Cover", rescheduled, updatedThumbnail);
    refreshSchedule(now);
    var updated = upcoming().get(0);
    assertThat(updated.path("scheduledStartAt").asText()).isEqualTo(rescheduled.toString());
    assertThat(updated.path("title").asText()).isEqualTo("Updated title Cover");
    assertThat(updated.path("thumbnailUrl").asText()).isEqualTo(updatedThumbnail);
    refreshSchedule(now.plusSeconds(5));
    server.verify(2, getRequestedFor(urlPathEqualTo("/videos")));

    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam("id", equalTo(yt(1)))
            .willReturn(okJson("{\"kind\":\"youtube#videoListResponse\",\"items\":[]}")));
    refreshSchedule(now.plusSeconds(3600));
    assertThat(upcoming().size()).isZero();
    assertThat(count("youtube_public_schedule")).isZero();
    assertThat(count("review_item")).isEqualTo(1);
  }

  @Test
  void scheduleFeedKeepsDayOldReservationsAndOmitsPrivateExpiredOrDisabledItems() throws Exception {
    var now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    var observed = now.minusSeconds(3600);
    scheduledVideo(1, "private", "Private title", now.plusSeconds(7200));
    push(pushMvc(observed), pushBody(1, observed.minusSeconds(1)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(count("youtube_public_schedule")).isZero();
    scheduledVideo(2, "public", "Public title Original", now.plusSeconds(7200));
    push(pushMvc(observed), pushBody(2, observed.minusSeconds(1)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    var items = upcoming();
    assertThat(items.size()).isEqualTo(1);
    assertThat(items.get(0).path("thumbnailUrl").isNull()).isTrue();
    writer.update("UPDATE app.channel SET collection_enabled=false WHERE id=?", CHANNEL);
    assertThat(upcoming().size()).isZero();
    writer.update("UPDATE app.channel SET collection_enabled=true WHERE id=?", CHANNEL);
    writer.execute("UPDATE app.youtube_public_schedule SET observed_at=now()-interval '1 day'");
    assertThat(upcoming().size()).isEqualTo(1);
    writer.execute(
        "UPDATE app.youtube_public_schedule SET observed_at=now()-interval '1 hour',scheduled_start_at=now()-interval '1 minute'");
    assertThat(upcoming().size()).isZero();
  }

  @Test
  void pushCreatesCandidateFromApiAndDeduplicatesWithoutCompletingDailyDiscovery()
      throws Exception {
    var client = pushMvc(NOW);
    videos(1);
    writer.execute("UPDATE app.cover_publication_control SET enabled=true");
    var body = pushBody(1, NOW.minusSeconds(1));
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(writer.queryForObject("SELECT source_title FROM app.review_item", String.class))
        .isEqualTo("Test Cover 1");
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    push(client, pushBody(1, NOW.minusSeconds(100)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    server.verify(1, getRequestedFor(urlPathEqualTo("/videos")));
    assertThat(writer.queryForObject("SELECT version FROM app.review_item", Long.class)).isZero();
    assertThat(count("song_entry")).isZero();
    assertThat(count("cover_auto_registration")).isZero();
    assertThat(count("discovery_channel_state")).isZero();
    assertThat(count("discovery_run")).isZero();
    client = pushMvc(NOW.plusSeconds(60));
    push(client, pushBody(1, NOW.plusSeconds(30)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(count("review_item")).isEqualTo(1);
    assertThat(writer.queryForObject("SELECT version FROM app.review_item", Long.class))
        .isEqualTo(1);
    server.verify(2, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void pushPreservesIgnoredCandidatesAndAlreadyRegisteredVideos() throws Exception {
    page(null, null, 1);
    videos(1);
    assertThat(run(NOW, false, 1).status()).isEqualTo("SUCCEEDED");
    writer.execute("UPDATE app.review_item SET review_status='IGNORED'");
    UUID song = UUID.randomUUID(), video = UUID.randomUUID();
    writer.update(
        "INSERT INTO app.song_entry(id,title,search_title,song_type) VALUES(?,'Registered','registered','COVER')",
        song);
    writer.update(
        "INSERT INTO app.video(id,song_id,youtube_id,channel_id,video_kind,availability,source_title,embeddable) VALUES(?,?,?,?,'OFFICIAL_COVER','PUBLIC','Registered',true)",
        video,
        song,
        yt(2),
        CHANNEL);
    server.resetRequests();
    var client = pushMvc(NOW.plusSeconds(60));
    for (int n : new int[] {1, 2})
      push(client, pushBody(n, NOW.plusSeconds(30)))
          .andExpect(
              org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                  .isNoContent());
    server.verify(0, getRequestedFor(urlPathEqualTo("/videos")));
    assertThat(count("review_item")).isEqualTo(1);
    assertThat(count("video")).isEqualTo(1);
    assertThat(writer.queryForObject("SELECT review_status FROM app.review_item", String.class))
        .isEqualTo("IGNORED");
  }

  @Test
  void pushApiFailureAndBusyCollectorReturnRetryable503WithoutLosingOrDuplicatingCandidate()
      throws Exception {
    var client = pushMvc(NOW);
    var body = pushBody(1, NOW.minusSeconds(1));
    server.stubFor(get(urlPathEqualTo("/videos")).willReturn(serverError()));
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isServiceUnavailable())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                .string("Retry-After", "60"));
    assertThat(count("review_item")).isZero();
    try (var lock = com.stelody.collector.service.CollectionLock.acquire(source)) {
      assertThat(lock).isNotNull();
      videos(1);
      push(client, body)
          .andExpect(
              org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                  .isServiceUnavailable());
    }
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(count("review_item")).isEqualTo(1);
  }

  @Test
  void pushAuthenticatesCapabilityAndSignatureBeforeParsingAndHandlesVerification()
      throws Exception {
    var client = pushMvc(NOW);
    var body = pushBody(1, NOW.minusSeconds(1));
    client
        .perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(pushPath())
                .content(body))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isForbidden());
    client
        .perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(pushPath())
                .header("X-Hub-Signature", "sha1=" + "0".repeat(40))
                .content(body))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isForbidden());
    byte[] mismatch = YouTubePushTest.feed("UC" + "b".repeat(22), yt(1), NOW);
    push(client, mismatch)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isBadRequest());
    push(
            client,
            "<!DOCTYPE feed [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><feed>&x;</feed>"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isBadRequest());
    push(client, new byte[com.stelody.collector.push.YouTubePushFeed.MAX_BYTES + 1])
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isPayloadTooLarge());
    server.stubFor(post(urlEqualTo("/subscribe")).willReturn(aResponse().withStatus(202)));
    pushSubscriptions.renew();
    client
        .perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(pushPath())
                .param("hub.mode", "subscribe")
                .param("hub.topic", com.stelody.collector.push.YouTubePushSettings.topic(YTCHANNEL))
                .param("hub.challenge", "challenge")
                .param("hub.lease_seconds", "86400"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string("challenge"));
    client
        .perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(pushPath())
                .param("hub.mode", "subscribe")
                .param("hub.topic", "https://attacker.invalid")
                .param("hub.challenge", "challenge")
                .param("hub.lease_seconds", "86400"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNotFound());
    client
        .perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                pushPath().replace(YouTubePushTest.settings().token(YTCHANNEL), "0".repeat(64))))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNotFound());
    server.verify(0, getRequestedFor(urlPathEqualTo("/videos")));
    assertThat(count("review_item")).isZero();
  }

  @Test
  void pushRejectsDisabledExternalAndMismatchedChannels() throws Exception {
    var client = pushMvc(NOW);
    videosFor("UC" + "b".repeat(22), "PUBLIC", 1);
    push(client, pushBody(1, NOW.minusSeconds(1)))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isServiceUnavailable());
    assertThat(count("review_item")).isZero();
    writer.execute("UPDATE app.channel SET collection_enabled=false");
    push(client, pushBody(1, NOW))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNotFound());
    writer.execute("UPDATE app.channel SET collection_enabled=true,channel_type='EXTERNAL'");
    push(client, pushBody(1, NOW))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNotFound());
    server.verify(1, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void pushRetriesWhenUploadIsNotYetVisibleInDataApi() throws Exception {
    var client = pushMvc(NOW);
    var body = pushBody(1, NOW.minusSeconds(1));
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .willReturn(okJson("{\"kind\":\"youtube#videoListResponse\",\"items\":[]}")));
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isServiceUnavailable());
    assertThat(count("review_item")).isZero();
    videos(1);
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(count("review_item")).isEqualTo(1);
  }

  @Test
  void pushPartialApiVisibilityDoesNotBlockAvailableVideosAndReplayFillsOnlyMissingOnes()
      throws Exception {
    var client = pushMvc(NOW);
    var first =
        new String(pushBody(1, NOW.minusSeconds(1)), java.nio.charset.StandardCharsets.UTF_8);
    var second =
        new String(pushBody(2, NOW.minusSeconds(1)), java.nio.charset.StandardCharsets.UTF_8);
    var body =
        first
            .replace("</feed>", second.substring(second.indexOf("<entry>")))
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var item =
        Map.of(
            "id",
            yt(1),
            "snippet",
            Map.of(
                "channelId",
                YTCHANNEL,
                "title",
                "First Cover",
                "publishedAt",
                "2026-09-01T00:00:00Z"),
            "status",
            Map.of("privacyStatus", "public", "embeddable", true),
            "contentDetails",
            Map.of("duration", "PT3M"));
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam("id", equalTo(yt(1) + "," + yt(2)))
            .willReturn(
                okJson(
                    mapper.writeValueAsString(
                        Map.of("kind", "youtube#videoListResponse", "items", List.of(item))))));
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isServiceUnavailable());
    assertThat(count("review_item")).isEqualTo(1);
    videos(2);
    push(client, body)
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isNoContent());
    assertThat(count("review_item")).isEqualTo(2);
    assertThat(
            writer.queryForObject(
                "SELECT version FROM app.review_item WHERE youtube_id=?", Long.class, yt(1)))
        .isZero();
    server.verify(
        1, getRequestedFor(urlPathEqualTo("/videos")).withQueryParam("id", equalTo(yt(2))));
  }
}
