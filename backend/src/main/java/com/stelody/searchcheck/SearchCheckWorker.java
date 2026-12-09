package com.stelody.searchcheck;

import com.stelody.collector.config.CollectorSettings;
import com.stelody.collector.domain.CollectionFailure;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@Profile("!collector")
@ConditionalOnProperty(name = "stelody.search-check.enabled", havingValue = "true")
public final class SearchCheckWorker {
  private static final Logger LOG = LoggerFactory.getLogger(SearchCheckWorker.class);
  private final SearchCheckService service;

  private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
  private final ExecutorService executor =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(64),
          runnable -> {
            Thread thread = new Thread(runnable, "search-check-detail");
            thread.setDaemon(true);
            return thread;
          },
          new ThreadPoolExecutor.AbortPolicy());

  @Autowired
  public SearchCheckWorker(DataSource source, Environment env) {
    String key = env.getProperty("stelody.collector.api-key", "");
    if (key.isBlank()) throw new IllegalArgumentException("SEARCH_CHECK_API_KEY_REQUIRED");
    var settings =
        new CollectorSettings(
            false,
            "",
            "",
            "",
            key,
            URI.create("https://www.googleapis.com/youtube/v3"),
            Duration.ofSeconds(3),
            Duration.ofSeconds(8),
            Duration.ofSeconds(45),
            1,
            Duration.ZERO);
    service =
        new SearchCheckService(
            source,
            new SearchProbe(settings),
            Clock.systemUTC(),
            env.getProperty("stelody.search-check.daily-limit", Integer.class, 0),
            env.getProperty("stelody.search-check.consecutive-misses", Integer.class, 3),
            DurationStyle.detectAndParse(env.getProperty("stelody.search-check.interval", "24h")));
  }

  SearchCheckWorker(SearchCheckService service) {
    this.service = service;
  }

  public void request(UUID song) {
    if (!pending.add(song)) return;
    try {
      executor.execute(
          () -> {
            try {
              service.check(song);
            } catch (Exception error) {
              LOG.warn(
                  "search-check failed code={}",
                  error instanceof CollectionFailure f ? f.code() : "SEARCH_CHECK_FAILED");
            } finally {
              pending.remove(song);
            }
          });
    } catch (RejectedExecutionException ignored) {
      pending.remove(song);
    }
  }

  @PreDestroy
  void close() {
    executor.shutdownNow();
  }
}
