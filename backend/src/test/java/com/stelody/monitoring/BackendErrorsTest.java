package com.stelody.monitoring;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.stelody.collector.config.CollectorSettings;
import com.stelody.collector.domain.CollectionFailure;
import com.stelody.collector.service.RegisteredVideoMetadataRefresh;
import com.stelody.export.config.ExportSettings;
import com.stelody.export.repository.ExportRepository;
import com.stelody.export.service.ExportWorker;
import com.stelody.export.service.YouTubeConnectionService;
import com.stelody.export.web.ExportException;
import com.stelody.export.youtube.YouTubePlaylistClient;
import com.stelody.milestone.MilestoneWorker;
import com.zaxxer.hikari.HikariDataSource;
import io.sentry.Attachment;
import io.sentry.Breadcrumb;
import io.sentry.Sentry;
import io.sentry.SentryEnvelope;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.Request;
import io.sentry.protocol.User;
import io.sentry.transport.ITransport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

abstract class SentryTestSupport {
  private final List<SentryEnvelope> envelopes = new ArrayList<>();
  SentryOptions options;
  ITransport transport;

  @BeforeEach
  void startSdkWithInMemoryTransport() throws Exception {
    options = SentryConfiguration.options(environment());
    transport = mock(ITransport.class);
    when(transport.isHealthy()).thenReturn(true);
    doAnswer(
            invocation -> {
              envelopes.add(invocation.getArgument(0));
              return null;
            })
        .when(transport)
        .send(any(), any());
    options.setTransportFactory((ignored, request) -> transport);
    Sentry.init(options);
  }

  @AfterEach
  void closeSdk() {
    Sentry.close();
  }

  static MockEnvironment environment() {
    return new MockEnvironment()
        .withProperty("stelody.monitoring.sentry-dsn", "https://public@example.invalid/1")
        .withProperty("stelody.monitoring.environment", "development")
        .withProperty("stelody.monitoring.release", "backend-test-release");
  }

  List<SentryEvent> events() throws Exception {
    var result = new ArrayList<SentryEvent>();
    for (var envelope : envelopes) {
      for (var item : envelope.getItems()) {
        var event = item.getEvent(options.getSerializer());
        if (event != null) result.add(event);
      }
    }
    return result;
  }

  String serialized() throws Exception {
    var output = new ByteArrayOutputStream();
    for (var envelope : envelopes) options.getSerializer().serialize(envelope, output);
    return output.toString(java.nio.charset.StandardCharsets.UTF_8);
  }
}

class BackendErrorsTest extends SentryTestSupport {
  @Test
  void serializesOnlyAllowlistedDataEvenWithContaminatedScopeAndNestedExceptions()
      throws Exception {
    var request = new Request();
    request.setUrl("https://stelody.fans/api/v1/auth/callback/google?code=PRIVATE_CODE");
    request.setQueryString("state=PRIVATE_STATE");
    request.setCookies("SESSION=PRIVATE_COOKIE");
    request.setData("PRIVATE_BODY");
    request.setHeaders(java.util.Map.of("Authorization", "Bearer PRIVATE_TOKEN"));
    var user = new User();
    user.setEmail("PRIVATE_EMAIL@example.com");
    user.setIpAddress("192.0.2.123");
    Sentry.configureScope(
        scope -> {
          scope.setRequest(request);
          scope.setUser(user);
          scope.setExtra("private", "PRIVATE_EXTRA");
          scope.setTag("private", "PRIVATE_TAG");
          scope.setTransaction("PRIVATE_TRANSACTION");
          scope.addBreadcrumb(new Breadcrumb("PRIVATE_LOG"));
          scope.addAttachment(new Attachment(new byte[0], "PRIVATE_ATTACHMENT"));
          scope.getContexts().put("private", "PRIVATE_CONTEXT");
        });
    var cause = new SQLException("password=PRIVATE_PASSWORD SQL PRIVATE_SQL");
    var error = new IllegalStateException("PRIVATE_MESSAGE", cause);
    error.addSuppressed(new IOException("PRIVATE_SUPPRESSED"));

    BackendErrors.capture(BackendErrors.Operation.VIDEO_COLLECTION, error);
    var event = events().getFirst();
    assertThat(event.getExceptions())
        .extracting(e -> e.getType())
        .containsExactly("SQLException", "IllegalStateException");
    assertThat(event.getExceptions())
        .allSatisfy(
            e -> {
              assertThat(e.getValue()).isEqualTo("[Filtered]");
              assertThat(e.getStacktrace().getFrames()).isNotEmpty();
            });
    assertThat(event.getEnvironment()).isEqualTo("development");
    assertThat(event.getRelease()).isEqualTo("backend-test-release");
    assertThat(event.getTag("backend.operation")).isEqualTo("VIDEO_COLLECTION");
    assertThat(event.getRequest()).isNull();
    assertThat(event.getUser()).isNull();
    assertThat(event.getTransaction()).isNull();
    assertThat(serialized()).doesNotContain("PRIVATE_", "192.0.2.123", "Authorization", "cookies");
  }

  @Test
  void arbitrarySdkEventsAreNotSent() throws Exception {
    Sentry.captureException(new IllegalStateException("PRIVATE_RAW"));
    Sentry.captureMessage("PRIVATE_MESSAGE");
    assertThat(events()).isEmpty();
  }

  @Test
  void excludesExpectedWorkflowFailuresButCapturesDatabaseAndProviderFailures() throws Exception {
    for (String code :
        List.of(
            "QUOTA_EXHAUSTED",
            "TIME_LIMIT",
            "COLLECTOR_BUSY",
            "VIDEO_NOT_READY",
            "CHANNEL_NOT_ALLOWED",
            "CHANNEL_UNAVAILABLE",
            "API_HTTP_404")) {
      BackendErrors.capture(BackendErrors.Operation.DISCOVERY, new CollectionFailure(code, false));
    }
    BackendErrors.capture(
        BackendErrors.Operation.PLAYLIST_EXPORT, new ExportException(409, "CONFLICT"));
    BackendErrors.capture(
        BackendErrors.Operation.PLAYLIST_EXPORT,
        new ExportException(503, "YOUTUBE_EXPORT_DISABLED"));
    BackendErrors.capture(
        BackendErrors.Operation.PLAYLIST_EXPORT,
        new YouTubePlaylistClient.Failure("YOUTUBE_RECONNECT_REQUIRED", false));
    assertThat(events()).isEmpty();
    BackendErrors.capture(
        BackendErrors.Operation.DISCOVERY, new CollectionFailure("API_IO_ERROR", true));
    BackendErrors.capture(BackendErrors.Operation.PLAYLIST_EXPORT, new SQLException("PRIVATE_SQL"));
    assertThat(events()).hasSize(2);
    assertThat(events().getFirst().getTag("error.code")).isEqualTo("API_IO_ERROR");
  }

  @Test
  void transportFailureDoesNotEscape() throws Exception {
    doThrow(new IOException("PRIVATE_TRANSPORT_ERROR")).when(transport).send(any(), any());
    assertThatCode(
            () ->
                BackendErrors.capture(
                    BackendErrors.Operation.DISCOVERY, new IllegalStateException("PRIVATE_ERROR")))
        .doesNotThrowAnyException();
  }

  @Test
  void disabledSdkDoesNotSend() throws Exception {
    Sentry.close();
    BackendErrors.capture(BackendErrors.Operation.DISCOVERY, new IllegalStateException());
    assertThat(events()).isEmpty();
  }

  @Test
  void nestedCauseCyclesAreBounded() throws Exception {
    var first = new RuntimeException("PRIVATE_FIRST");
    var second = new RuntimeException("PRIVATE_SECOND", first);
    first.initCause(second);
    BackendErrors.capture(BackendErrors.Operation.DISCOVERY, first);
    assertThat(events().getFirst().getExceptions()).hasSize(2);
  }

  @Test
  void realMetadataWorkerReportsCaughtDatabaseFailure() throws Exception {
    var source = mock(DataSource.class);
    when(source.getConnection()).thenThrow(new SQLException("PRIVATE_DATABASE_URL"));
    var settings = mock(CollectorSettings.class);
    var worker = new RegisteredVideoMetadataRefresh(source, settings, Clock.systemUTC(), d -> {});
    assertThatCode(worker::tick).doesNotThrowAnyException();
    assertThat(events())
        .singleElement()
        .satisfies(
            e -> assertThat(e.getTag("backend.operation")).isEqualTo("VIDEO_METADATA_REFRESH"));
    assertThat(serialized()).doesNotContain("PRIVATE_");
  }

  @Test
  void realExportWorkerReportsCaughtDatabaseFailureWithoutChangingTaskState() throws Exception {
    var source = mock(DataSource.class);
    var settings = mock(ExportSettings.class);
    when(settings.enabled()).thenReturn(true);
    when(source.getConnection()).thenThrow(new SQLException("PRIVATE_EXPORT_SQL"));
    var store = mock(ExportRepository.class);
    var worker =
        new ExportWorker(
            source,
            store,
            settings,
            mock(YouTubeConnectionService.class),
            mock(YouTubePlaylistClient.class));
    assertThatCode(worker::tick).doesNotThrowAnyException();
    verifyNoInteractions(store);
    assertThat(events())
        .singleElement()
        .satisfies(e -> assertThat(e.getTag("backend.operation")).isEqualTo("PLAYLIST_EXPORT"));
  }

  @Test
  void realMilestoneWorkerReportsFailureEvenWhenPersistingFailureAlsoFails() throws Exception {
    var source = mock(HikariDataSource.class);
    when(source.getConnection()).thenThrow(new SQLException("PRIVATE_DATABASE"));
    var settings = mock(CollectorSettings.class);
    when(settings.enabled()).thenReturn(true);
    var clock = Clock.fixed(Instant.parse("2026-12-09T00:02:00Z"), ZoneOffset.UTC);
    var worker = new MilestoneWorker(source, settings, clock, delay -> {});
    assertThatCode(worker::tick).doesNotThrowAnyException();
    assertThat(events())
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getTag("backend.operation")).isEqualTo("MILESTONE_COLLECTION"));
    assertThat(serialized()).doesNotContain("PRIVATE_DATABASE");
  }
}
