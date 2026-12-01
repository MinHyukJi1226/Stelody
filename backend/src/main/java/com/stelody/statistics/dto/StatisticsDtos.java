package com.stelody.statistics.dto;

import com.stelody.song.dto.SongDtos;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class StatisticsDtos {
  private StatisticsDtos() {}

  @Schema(requiredProperties = {"date", "viewCount", "observedAt", "source"})
  public record Point(
      LocalDate date,
      @Schema(nullable = true) Long viewCount,
      @Schema(nullable = true) Instant observedAt,
      @Schema(nullable = true) String source) {}

  @Schema(
      requiredProperties = {
        "songId",
        "videoId",
        "youtubeId",
        "timeZone",
        "days",
        "startDate",
        "endDate",
        "collectionStartedAt",
        "latestViewCount",
        "latestObservedAt",
        "publicationId",
        "publishedAt",
        "points"
      })
  public record Views(
      UUID songId,
      UUID videoId,
      String youtubeId,
      String timeZone,
      int days,
      LocalDate startDate,
      LocalDate endDate,
      @Schema(nullable = true) Instant collectionStartedAt,
      @Schema(
              nullable = true,
              description = "정각·추가 수집 중 최신 실제 대표 영상 관측값. 목록 정렬 기준과 독립적이며 감소도 반영합니다.")
          Long latestViewCount,
      @Schema(nullable = true, description = "latestViewCount와 동일한 실제 관측 시각입니다.")
          Instant latestObservedAt,
      @Schema(nullable = true) UUID publicationId,
      @Schema(nullable = true) Instant publishedAt,
      List<Point> points) {}

  @Schema(
      requiredProperties = {
        "rank",
        "song",
        "increase",
        "startViewCount",
        "endViewCount",
        "startObservedAt",
        "endObservedAt"
      })
  public record RisingItem(
      int rank,
      SongDtos.Card song,
      long increase,
      long startViewCount,
      long endViewCount,
      Instant startObservedAt,
      Instant endObservedAt) {}

  @Schema(requiredProperties = {"song"})
  public record PublicRisingItem(SongDtos.Card song) {}

  @Schema(requiredProperties = {"status", "publicationId", "referenceAt", "items"})
  public record PublicTrending(
      String status,
      @Schema(nullable = true) UUID publicationId,
      @Schema(nullable = true) Instant referenceAt,
      List<PublicRisingItem> items) {
    public static PublicTrending from(Trending value) {
      return new PublicTrending(
          value.status(),
          value.publicationId(),
          value.referenceAt(),
          value.items().stream().map(item -> new PublicRisingItem(item.song())).toList());
    }
  }

  @Schema(
      requiredProperties = {
        "status",
        "metricSource",
        "periodHours",
        "toleranceMinutes",
        "publicationId",
        "referenceAt",
        "items"
      })
  public record Trending(
      String status,
      String metricSource,
      int periodHours,
      @Schema(description = "고정 비교 허용 폭을 두지 않아 0을 반환합니다. 30일 보관 기록 중 24시간 전 이전의 마지막 관측을 사용합니다.")
          int toleranceMinutes,
      @Schema(nullable = true) UUID publicationId,
      @Schema(nullable = true) Instant referenceAt,
      List<RisingItem> items) {}
}
