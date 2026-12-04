package com.stelody.searchcheck;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SearchCheckWorkerTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withBean(DataSource.class, DriverManagerDataSource::new)
          .withUserConfiguration(SearchCheckWorker.class);

  @Test
  void defaultDoesNotStartWorkerOrConsumeApiCalls() {
    runner.run(context -> assertThat(context).doesNotHaveBean(SearchCheckWorker.class));
  }

  @Test
  void enabledSettingsCreateOnDemandWorkerWithoutScheduler() {
    runner
        .withPropertyValues(
            "stelody.search-check.enabled=true",
            "stelody.collector.api-key=test-key",
            "stelody.search-check.interval=24h")
        .run(
            context -> {
              assertThat(context).hasSingleBean(SearchCheckWorker.class);
              assertThat(context).doesNotHaveBean("searchCheckScheduler");
            });
  }

  @Test
  void negativeDailyAllowanceIsRejected() {
    runner
        .withPropertyValues(
            "stelody.search-check.enabled=true",
            "stelody.collector.api-key=test-key",
            "stelody.search-check.daily-limit=-1")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void requestReturnsDuringSearchAndConcurrentSelectionsAreCoalesced() throws Exception {
    var service = mock(SearchCheckService.class);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    UUID song = UUID.randomUUID();
    when(service.check(song))
        .thenAnswer(
            call -> {
              started.countDown();
              if (!release.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("test release timeout");
              return 1;
            });
    var worker = new SearchCheckWorker(service);
    try {
      assertTimeoutPreemptively(Duration.ofSeconds(2), () -> worker.request(song));
      assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
      for (int i = 0; i < 20; i++) worker.request(song);
      verify(service, times(1)).check(song);
    } finally {
      release.countDown();
      worker.close();
    }
  }

  @Test
  void enablingWithoutKeyFailsClearly() {
    runner
        .withPropertyValues("stelody.search-check.enabled=true")
        .run(context -> assertThat(context).hasFailed());
  }
}
