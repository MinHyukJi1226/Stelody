package com.stelody.statistics;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.stelody.song.repository.SongRepository;
import com.stelody.statistics.repository.StatisticsQueries;
import com.stelody.statistics.service.ViewStatisticsService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;

class ViewStatisticsServiceTest {
  @ParameterizedTest
  @CsvSource({"false,false", "true,false", "false,true"})
  void rankingNeedsBothOperationalEnableAndPolicyConfirmation(boolean enabled, boolean allowed) {
    var songs = mock(SongRepository.class);
    var queries = mock(StatisticsQueries.class);
    var service =
        new ViewStatisticsService(
            songs,
            queries,
            Clock.systemUTC(),
            mock(com.stelody.catalog.repository.LatestVideoViews.class),
            enabled,
            allowed,
            false,
            new MockEnvironment());
    var response = service.trending(20);
    assertThat(response.status()).isEqualTo("DISABLED");
    assertThat(response.items()).isEmpty();
    assertThat(response.referenceAt()).isNull();
    verifyNoInteractions(songs, queries);
  }

  @ParameterizedTest
  @CsvSource({
    "development,true,READY", "development,false,STALE", "prod,true,STALE",
    "render,true,STALE", "test,true,STALE", "development+prod,true,STALE",
    "development+render,true,STALE"
  })
  void snapshotModeKeepsOriginalReferenceOnlyInDedicatedDevelopment(
      String profiles, boolean snapshot, String expected) {
    var now = Instant.parse("2026-12-01T12:00:00Z");
    var reference = now.minusSeconds(2 * 86400);
    var publication = UUID.randomUUID();
    var queries = mock(StatisticsQueries.class);
    var songs = mock(SongRepository.class);
    when(queries.publication())
        .thenReturn(new StatisticsQueries.Publication(publication, reference, true));
    when(queries.rising(publication, reference, 20)).thenReturn(List.of());
    when(songs.findAll(List.of(), publication)).thenReturn(List.of());
    when(songs.cards(List.of())).thenReturn(List.of());
    var environment = new MockEnvironment();
    environment.setActiveProfiles(profiles.split("\\+"));
    var service =
        new ViewStatisticsService(
            songs,
            queries,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(com.stelody.catalog.repository.LatestVideoViews.class),
            true,
            true,
            snapshot,
            environment);
    var result = service.trending(20);
    assertThat(result.status()).isEqualTo(expected);
    assertThat(result.referenceAt()).isEqualTo(reference);
    if (expected.equals("READY")) verify(queries).rising(publication, reference, 20);
    else verify(queries, never()).rising(any(), any(), anyInt());
  }

  @ParameterizedTest
  @CsvSource({"development", "prod"})
  void snapshotModeStillRejectsFuturePublications(String profile) {
    var now = Instant.parse("2026-12-01T12:00:00Z");
    var queries = mock(StatisticsQueries.class);
    when(queries.publication())
        .thenReturn(new StatisticsQueries.Publication(UUID.randomUUID(), now.plusSeconds(1), true));
    var environment = new MockEnvironment();
    environment.setActiveProfiles(profile);
    var service =
        new ViewStatisticsService(
            mock(SongRepository.class),
            queries,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(com.stelody.catalog.repository.LatestVideoViews.class),
            true,
            true,
            true,
            environment);
    assertThat(service.trending(20).status()).isEqualTo("STALE");
    verify(queries, never()).rising(any(), any(), anyInt());
  }
}
