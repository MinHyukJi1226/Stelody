package com.stelody.review;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.stelody.collector.config.CollectorSettings;
import com.stelody.review.domain.OriginalCredits;
import com.stelody.review.youtube.YouTubeOriginalLookup;
import com.stelody.review.youtube.YouTubeOriginalLookup.Target;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.ObjectMapper;

class YouTubeOriginalLookupTest {
  static final String SOURCE = "cover000001", SECOND = "cover000002", ORIGINAL = "original001";
  static final String MEMBER = "UC" + "m".repeat(22), ARTIST = "UC" + "a".repeat(22);
  final UUID first = new UUID(0, 1), second = new UUID(0, 2);
  WireMockServer server;

  @BeforeEach
  void start() {
    server = new WireMockServer(0);
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop();
  }

  YouTubeOriginalLookup client(String key) {
    return new YouTubeOriginalLookup(
        new CollectorSettings(
            false,
            "",
            "",
            "",
            key,
            URI.create(server.baseUrl()),
            Duration.ofMillis(100),
            Duration.ofMillis(300),
            Duration.ofSeconds(2),
            1,
            Duration.ZERO));
  }

  Target target(UUID id, String video) {
    return new Target(id, video, MEMBER, List.of("Milky Way"), List.of(), null);
  }

  Map<String, Object> video(
      String id, String channel, String name, String title, String description) {
    return Map.of(
        "id",
        id,
        "snippet",
        Map.of(
            "channelId", channel, "channelTitle", name, "title", title, "description", description),
        "status",
        Map.of("privacyStatus", "public"));
  }

  void videos(String ids, List<Map<String, Object>> items) {
    server.stubFor(
        get(urlPathEqualTo("/videos"))
            .withQueryParam("id", equalTo(ids))
            .willReturn(
                okJson(
                    new ObjectMapper()
                        .writeValueAsString(
                            Map.of("kind", "youtube#videoListResponse", "items", items)))));
  }

  void search(String... ids) {
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .willReturn(
                okJson(
                    new ObjectMapper()
                        .writeValueAsString(
                            Map.of(
                                "kind",
                                "youtube#searchListResponse",
                                "items",
                                Arrays.stream(ids)
                                    .map(id -> Map.of("id", Map.of("videoId", id)))
                                    .toList())))));
  }

  @Test
  void rejectsWrongOriginalSharingOnlyFeaturedPerformer() {
    videos(
        SOURCE,
        List.of(
            video(
                SOURCE,
                MEMBER,
                "Member",
                "First Song",
                "Original: Artist - First Song (feat. Guest)\nhttps://youtu.be/" + ORIGINAL)));
    videos(
        ORIGINAL,
        List.of(video(ORIGINAL, ARTIST, "Label", "Artist - Second Song (feat. Guest)", "")));
    assertThat(
            client("key")
                .findAutomatic(
                    new Target(first, SOURCE, MEMBER, List.of("First Song"), List.of(), null)))
        .isEmpty();
  }

  @Test
  void searchesBilingualCreditWithoutAnOriginalLinkOrKnownArtist() {
    videos(
        SOURCE,
        List.of(video(SOURCE, MEMBER, "Member", "Song (ソング)", "Original: Artist - Song (ソング)")));
    search(ORIGINAL);
    videos(ORIGINAL, List.of(video(ORIGINAL, ARTIST, "Artist official", "Song (ソング)", "")));
    assertThat(
            client("key")
                .findAutomatic(
                    new Target(
                        first,
                        SOURCE,
                        MEMBER,
                        OriginalCredits.titles("Song (ソング)"),
                        List.of(),
                        null)))
        .isPresent();
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void verifiesSleepingTownFromAttachedOfficialSuffix() {
    videos(
        SOURCE,
        List.of(
            video(
                SOURCE,
                MEMBER,
                "Member",
                "cover",
                "Original: ねむるまち feat.yama\nhttps://youtu.be/" + ORIGINAL)));
    videos(
        ORIGINAL,
        List.of(video(ORIGINAL, ARTIST, "くじらofficial", "ねむるまち feat.yama (Official Video)", "")));
    assertThat(
            client("key")
                .findAutomatic(
                    new Target(
                        first, SOURCE, MEMBER, List.of("ねむるまち", "잠드는 거리"), List.of("くじら"), null)))
        .hasValueSatisfying(e -> assertThat(e.artists()).containsExactly("くじら"));
  }

  @Test
  void verifiesDescriptionAndOriginalCreditsDespiteDifferentChannelName() {
    videos(
        SOURCE,
        List.of(
            video(
                SOURCE,
                MEMBER,
                "Member",
                "cover",
                "Original: ABM - '야라라라' (YARARARA) feat. 重音テト\nhttps://youtu.be/" + ORIGINAL)));
    videos(
        ORIGINAL,
        List.of(
            video(
                ORIGINAL,
                ARTIST,
                "AnythingBecomeMoe",
                "[MV] ABM - 'ヤラララ' (YARARARA) feat. 重音テト",
                "")));
    assertThat(
            client("key")
                .findAutomatic(new Target(first, SOURCE, MEMBER, List.of("야라라라"), List.of(), null)))
        .hasValueSatisfying(e -> assertThat(e.artists()).containsExactly("ABM"));
    videos(
        ORIGINAL,
        List.of(
            video(
                ORIGINAL,
                ARTIST,
                "AnythingBecomeMoe",
                "[MV] Other - 'ヤラララ' (YARARARA) feat. 重音テト",
                "")));
    assertThat(
            client("key")
                .findAutomatic(new Target(first, SOURCE, MEMBER, List.of("야라라라"), List.of(), null)))
        .isEmpty();
  }

  @Test
  void explicitOriginalCreditIsReadLiveAndNoSearchOrArbitraryUrlFetchIsNeeded() {
    videos(
        SOURCE,
        List.of(
            video(
                SOURCE,
                MEMBER,
                "Member",
                "Milky Way",
                "Original: Artist\nhttps://youtu.be/" + ORIGINAL + "\nMix: Engineer")));
    videos(
        ORIGINAL,
        List.of(video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way [Official MV]", "")));
    var found = client("key").find(List.of(target(first, SOURCE))).get(first).evidence();
    assertThat(found.artists()).containsExactly("Artist");
    assertThat(found.title()).isEqualTo("Milky Way");
    assertThat(found.method()).isEqualTo("DESCRIPTION");
    assertThat(found.sourceUrl()).isEqualTo(OriginalCredits.url(SOURCE));
    server.verify(0, getRequestedFor(urlPathEqualTo("/search")));
    server.verify(
        getRequestedFor(urlPathEqualTo("/videos"))
            .withHeader("X-Goog-Api-Key", equalTo("key"))
            .withoutQueryParam("key"));
  }

  @Test
  void automaticSearchNeedsArtistEvidenceAndOneMatchingRelease() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "")));
    assertThat(client("key").findAutomatic(target(first, SOURCE))).isEmpty();
    server.verify(0, getRequestedFor(urlPathEqualTo("/search")));

    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "원곡자: Artist")));
    search(ORIGINAL, "original002");
    videos(
        ORIGINAL + ",original002",
        List.of(
            video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way [Official MV]", ""),
            video("original002", ARTIST, "Artist", "Artist - Milky Way [Official Audio]", "")));
    assertThat(client("key").findAutomatic(target(first, SOURCE))).isEmpty();

    search(ORIGINAL);
    videos(
        ORIGINAL,
        List.of(video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way [Official MV]", "")));
    assertThat(client("key").findAutomatic(target(first, SOURCE)))
        .hasValueSatisfying(
            evidence -> {
              assertThat(evidence.videoId()).isEqualTo(ORIGINAL);
              assertThat(evidence.artists()).containsExactly("Artist");
            });
  }

  @Test
  void absentCreditSearchesTitleAndRejectsCoverBeforeChoosingArtistMatchingOriginal() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "Mix: Engineer")));
    search("original001", "original002");
    videos(
        "original001,original002",
        List.of(
            video("original001", ARTIST, "Artist", "Artist - Milky Way Cover", ""),
            video("original002", ARTIST, "Artist", "Artist - Milky Way [Official MV]", "")));
    var found = client("key").find(List.of(target(first, SOURCE))).get(first).evidence();
    assertThat(found.videoId()).isEqualTo("original002");
    assertThat(found.method()).isEqualTo("SEARCH");
    server.verify(
        getRequestedFor(urlPathEqualTo("/search"))
            .withQueryParam("q", containing("Milky Way"))
            .withQueryParam("maxResults", equalTo("5"))
            .withQueryParam("type", equalTo("video")));
  }

  @Test
  void genericOriginalSongTextDoesNotBecomeAMandatoryArtistDuringSearch() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "Original: Milky Way")));
    search(ORIGINAL);
    videos(
        ORIGINAL,
        List.of(video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way [Official MV]", "")));
    var results = client("key").find(List.of(target(first, SOURCE)));
    assertThat(results).containsKey(first);
    var found = results.get(first);
    assertThat(found.evidence().artists()).containsExactly("Artist");
    assertThat(found.evidence().videoId()).isEqualTo(ORIGINAL);
    server.verify(
        getRequestedFor(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("Milky Way original")));
  }

  @Test
  void explicitArtistRemainsAMandatoryCreditDuringSearch() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "원곡자: Artist")));
    search("original001", "original002");
    videos(
        "original001,original002",
        List.of(
            video("original001", ARTIST, "Other", "Other - Milky Way", ""),
            video("original002", ARTIST, "Artist", "Artist - Milky Way", "")));
    var found = client("key").find(List.of(target(first, SOURCE))).get(first).evidence();
    assertThat(found.artists()).containsExactly("Artist");
    assertThat(found.videoId()).isEqualTo("original002");
    server.verify(
        getRequestedFor(urlPathEqualTo("/search"))
            .withQueryParam("q", equalTo("Milky Way Artist original")));
  }

  @Test
  void genericSongTextCannotReuseKnownWorkByCoincidingWithItsArtistName() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "Original: Milky Way")));
    search(ORIGINAL);
    videos(ORIGINAL, List.of(video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way", "")));
    var target =
        new Target(
            first, SOURCE, MEMBER, List.of("Milky Way"), List.of("Milky Way"), "original002");
    var found = client("key").find(List.of(target)).get(first).evidence();
    assertThat(found.videoId()).isEqualTo(ORIGINAL);
    assertThat(found.artists()).containsExactly("Artist");
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void differentArtistsWithSameSongTitleAreNotResolvedBySearchRanking() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "")));
    search("original001", "original002");
    videos(
        "original001,original002",
        List.of(
            video("original001", ARTIST, "A", "A - Milky Way", ""),
            video("original002", ARTIST, "B", "B - Milky Way", "")));
    assertThat(client("key").find(List.of(target(first, SOURCE))).get(first).ambiguous()).isTrue();
  }

  @Test
  void quotaFailureKeepsExplicitArtistAndStopsFurtherRequestsInSameBatch() {
    videos(
        SOURCE + "," + SECOND,
        List.of(
            video(SOURCE, MEMBER, "Member", "Milky Way", "원곡자: Artist"),
            video(SECOND, MEMBER, "Member", "Milky Way", "")));
    server.stubFor(
        get(urlPathEqualTo("/search"))
            .willReturn(
                aResponse()
                    .withStatus(403)
                    .withBody("{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}")));
    var results = client("key").find(List.of(target(first, SOURCE), target(second, SECOND)));
    assertThat(results.get(first).evidence().artists()).containsExactly("Artist");
    assertThat(results.get(first).evidence().videoId()).isNull();
    assertThat(results).doesNotContainKey(second);
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void repeatedSongSearchIsCachedWithinOneBatchAndApiFailureReturnsNoInventedInformation() {
    videos(
        SOURCE + "," + SECOND,
        List.of(
            video(SOURCE, MEMBER, "Member", "Milky Way", ""),
            video(SECOND, MEMBER, "Member", "Milky Way", "")));
    search(ORIGINAL);
    videos(ORIGINAL, List.of(video(ORIGINAL, ARTIST, "Artist", "Artist - Milky Way", "")));
    assertThat(client("key").find(List.of(target(first, SOURCE), target(second, SECOND))))
        .hasSize(2);
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
    server.verify(
        1, getRequestedFor(urlPathEqualTo("/videos")).withQueryParam("id", equalTo(ORIGINAL)));
    server.resetAll();
    server.stubFor(get(urlPathEqualTo("/videos")).willReturn(aResponse().withStatus(500)));
    assertThat(client("key").find(List.of(target(first, SOURCE)))).isEmpty();
    server.verify(1, getRequestedFor(urlPathEqualTo("/videos")));
  }

  @Test
  void conflictOrDifferentChannelCannotBecomeOriginalMetadata() {
    videos(
        SOURCE,
        List.of(
            video(
                SOURCE,
                MEMBER,
                "Member",
                "Milky Way",
                "Original: https://youtu.be/original001\n原曲: https://youtu.be/original002")));
    assertThat(client("key").find(List.of(target(first, SOURCE))).get(first).ambiguous()).isTrue();
    server.verify(0, getRequestedFor(urlPathEqualTo("/search")));
    videos(
        SOURCE,
        List.of(
            video(SOURCE, ARTIST, "Other", "Milky Way", "Original: https://youtu.be/" + ORIGINAL)));
    assertThat(client("key").find(List.of(target(first, SOURCE)))).isEmpty();
    server.verify(
        0, getRequestedFor(urlPathEqualTo("/videos")).withQueryParam("id", equalTo(ORIGINAL)));
  }

  @Test
  void existingOriginalNeedsCreditAgreementAndIsReusedWithoutSearchingWhenItMatches() {
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "원곡자: Artist")));
    var known =
        new Target(
            first, SOURCE, MEMBER, List.of("Milky Way"), List.of("Artist", "아티스트"), ORIGINAL);
    var evidence = client("key").find(List.of(known)).get(first).evidence();
    assertThat(evidence.videoId()).isEqualTo(ORIGINAL);
    server.verify(0, getRequestedFor(urlPathEqualTo("/search")));
    server.resetAll();
    videos(SOURCE, List.of(video(SOURCE, MEMBER, "Member", "Milky Way", "")));
    search("original002");
    videos("original002", List.of(video("original002", ARTIST, "Other", "Other - Milky Way", "")));
    var different = client("key").find(List.of(known)).get(first).evidence();
    assertThat(different.artists()).containsExactly("Other");
    server.verify(1, getRequestedFor(urlPathEqualTo("/search")));
  }

  @Test
  void missingApiKeyUsesNoExternalCalls() {
    assertThat(client("").find(List.of(target(first, SOURCE)))).isEmpty();
    server.verify(0, getRequestedFor(anyUrl()));
  }
}
