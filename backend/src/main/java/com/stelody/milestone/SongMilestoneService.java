package com.stelody.milestone;

import com.stelody.catalog.web.CatalogException;
import com.stelody.song.repository.SongRepository;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SongMilestoneService {
  private final JdbcClient jdbc;
  private final SongRepository songs;
  private final Clock clock;

  public SongMilestoneService(JdbcClient jdbc, SongRepository songs, Clock clock) {
    this.jdbc = jdbc;
    this.songs = songs;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public MilestoneDtos.History history(UUID id, int size, String cursor, String youtubeId) {
    if (size < 1 || size > 100) throw invalid();
    if (youtubeId != null && !youtubeId.matches("[A-Za-z0-9_-]{11}")) throw invalid();
    var now = clock.instant();
    var song = songs.find(id, songs.publication()).orElseThrow(CatalogException::missing);
    var video =
        youtubeId == null
            ? new SongRepository.VideoIdentity(song.videoId(), song.youtubeId())
            : songs.findVideo(id, youtubeId).orElseThrow(CatalogException::missing);
    long before = Long.MAX_VALUE;
    if (cursor != null) {
      try {
        if (cursor.isEmpty() || cursor.length() > 256) throw invalid();
        var parts =
            new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                .split("\\|", -1);
        if (parts.length != 4 || !parts[0].equals("1") || !UUID.fromString(parts[1]).equals(id))
          throw invalid();
        if (!UUID.fromString(parts[2]).equals(video.id())) {
          throw new CatalogException(
              409, "MILESTONE_VIDEO_CHANGED", "조회 영상이 변경되었습니다. 처음부터 조회해 주세요");
        }
        before = Long.parseLong(parts[3]);
        if (before < MilestonePolicy.STEP || before % MilestonePolicy.STEP != 0) throw invalid();
      } catch (CatalogException e) {
        throw e;
      } catch (RuntimeException e) {
        throw invalid();
      }
    }
    var rows =
        jdbc.sql(
                """
        SELECT target,detected_at FROM app.view_milestone_event
        WHERE video_id=:video AND detected_at>=:oldest AND detected_at<=:now AND target<:before
        ORDER BY target DESC LIMIT :limit
        """)
            .param("video", video.id())
            .param("oldest", Timestamp.from(MilestonePolicy.historyCutoff(now)))
            .param("now", Timestamp.from(now))
            .param("before", before)
            .param("limit", size + 1)
            .query(
                (r, n) ->
                    new MilestoneDtos.HistoryItem(r.getLong(1), r.getTimestamp(2).toInstant()))
            .list();
    boolean hasNext = rows.size() > size;
    var items = rows.stream().limit(size).toList();
    String next =
        hasNext
            ? Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    ("1|" + id + "|" + video.id() + "|" + items.getLast().target())
                        .getBytes(StandardCharsets.UTF_8))
            : null;
    return new MilestoneDtos.History(
        id,
        video.id(),
        video.youtubeId(),
        MilestonePolicy.HISTORY_MONTHS,
        now,
        items,
        hasNext,
        next);
  }

  private static CatalogException invalid() {
    return new CatalogException(400, "INVALID_MILESTONE_QUERY", "마일스톤 조회 개수 또는 커서를 확인해 주세요");
  }
}
