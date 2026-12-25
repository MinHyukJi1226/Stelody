package com.stelody.song.service;

import com.stelody.catalog.repository.LatestVideoViews;
import com.stelody.catalog.web.CatalogException;
import com.stelody.searchcheck.SearchCheckWorker;
import com.stelody.song.domain.SongCursor;
import com.stelody.song.domain.SongQuery;
import com.stelody.song.domain.SongRecommendations;
import com.stelody.song.dto.SongDtos;
import com.stelody.song.repository.SongRepository;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SongService {
  private final SongRepository songs;
  private final SongCursor cursors;
  private final LatestVideoViews latest;
  private final Clock clock;
  private final ObjectProvider<SearchCheckWorker> searchChecks;

  public SongService(
      SongRepository songs,
      SongCursor cursors,
      LatestVideoViews latest,
      Clock clock,
      ObjectProvider<SearchCheckWorker> searchChecks) {
    this.songs = songs;
    this.cursors = cursors;
    this.latest = latest;
    this.clock = clock;
    this.searchChecks = searchChecks;
  }

  public SongDtos.Page list(SongQuery query, String cursor) {
    var publication = songs.publication();
    var position = cursors.decode(cursor, query, publication);
    if (query.emptySearch()) return new SongDtos.Page(List.of(), null, false, 0);
    long totalCount = songs.count(query, publication);
    var rows = songs.list(query, publication, position);
    boolean more = rows.size() > query.size();
    var page = more ? rows.subList(0, query.size()) : rows;
    String next = null;
    if (more) {
      var last = page.getLast();
      next =
          cursors.encode(
              query, publication, last.rank(), last.viewCount(), last.publishedAt(), last.id());
    }
    return new SongDtos.Page(songs.cards(page), next, more, totalCount);
  }

  public SongDtos.Years years() {
    return new SongDtos.Years(songs.years());
  }

  public SongDtos.Detail detail(UUID id) {
    return detail(id, null);
  }

  private SongDtos.Detail detail(UUID id, String youtubeId) {
    var publication = songs.publication();
    var row = songs.find(id, publication).orElseThrow(CatalogException::missing);
    var now = clock.instant();
    var videos = latest.videos(songs.videos(id, publication, now), now);
    var representative =
        videos.stream()
            .filter(v -> v.id().equals(row.videoId()))
            .findFirst()
            .orElseThrow(CatalogException::missing);
    var selected =
        videos.stream()
            .filter(v -> v.embeddable() && v.youtubeId().equals(youtubeId))
            .findFirst()
            .orElse(representative);
    var detail =
        new SongDtos.Detail(
            latest.card(songs.cards(List.of(row)).getFirst(), row.videoId(), now),
            representative,
            videos,
            selected,
            new SongDtos.SearchHelp(
                row.searchVisibility(), row.recommendedQuery(), row.checkedAt()),
            songs.cards(songs.related(row, publication)),
            songs.links(id, null),
            songs.karaoke(id, null),
            row.workId() == null
                ? null
                : new SongDtos.WorkResources(
                    row.workId(),
                    songs.links(null, row.workId()),
                    songs.karaoke(null, row.workId())));
    searchChecks.ifAvailable(worker -> worker.request(id));
    return detail;
  }

  public SongDtos.Detail detailByYoutube(String youtubeId) {
    if (youtubeId == null || !youtubeId.matches("[A-Za-z0-9_-]{11}"))
      throw CatalogException.missing();
    return detail(
        songs.findIdByYoutubeId(youtubeId).orElseThrow(CatalogException::missing), youtubeId);
  }

  public SongDtos.Recommendations recommendations(int size) {
    if (size < 1 || size > 20) throw CatalogException.invalid();
    var ids = SongRecommendations.select(songs.recommendationCandidates(), size);
    if (ids.isEmpty()) return new SongDtos.Recommendations(List.of());
    var rows =
        songs.findAll(ids, songs.publication()).stream()
            .collect(Collectors.toMap(SongRepository.Row::id, Function.identity()));
    return new SongDtos.Recommendations(songs.cards(ids.stream().map(rows::get).toList()));
  }
}
