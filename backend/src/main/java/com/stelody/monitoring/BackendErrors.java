package com.stelody.monitoring;

import com.stelody.collector.domain.CollectionFailure;
import com.stelody.export.web.ExportException;
import com.stelody.export.youtube.YouTubePlaylistClient;
import io.sentry.Hint;
import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.SentryLevel;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryStackFrame;
import io.sentry.protocol.SentryStackTrace;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Explicit boundaries only; never pass exception messages or arbitrary context to the SDK. */
public final class BackendErrors {
  public enum Operation {
    API,
    VIDEO_COLLECTION,
    DISCOVERY,
    COLLECTION_RETRY,
    COLLECTION_SETUP,
    COLLECTION_SCHEDULE,
    PREMIERE_REFRESH,
    VIDEO_METADATA_REFRESH,
    REVIEW_METADATA_RECOVERY,
    MILESTONE_COLLECTION,
    PUSH_SUBSCRIPTION,
    PLAYLIST_EXPORT
  }

  private static final Set<String> EXPECTED_COLLECTION =
      Set.of(
          "QUOTA_EXHAUSTED",
          "TIME_LIMIT",
          "COLLECTOR_BUSY",
          "VIDEO_NOT_READY",
          "CHANNEL_NOT_ALLOWED",
          "CHANNEL_UNAVAILABLE",
          "API_HTTP_404");
  private static final Set<String> EXPECTED_EXPORT =
      Set.of(
          "YOUTUBE_RECONNECT_REQUIRED",
          "REMOTE_PLAYLIST_CHANGED",
          "YOUTUBE_VIDEO_UNAVAILABLE",
          "YOUTUBE_RESULT_UNCONFIRMED",
          "YOUTUBE_QUOTA_EXCEEDED");

  private BackendErrors() {}

  public static void capture(Operation operation, Throwable error) {
    if (expected(error)) return;
    send(() -> event(operation, error));
  }

  private static boolean expected(Throwable error) {
    if (error instanceof CollectionFailure failure && EXPECTED_COLLECTION.contains(failure.code()))
      return true;
    if (error instanceof ExportException failure
        && (failure.status() < 500 || failure.code().equals("YOUTUBE_EXPORT_DISABLED")))
      return true;
    return error instanceof YouTubePlaylistClient.Failure failure
        && EXPECTED_EXPORT.contains(failure.code());
  }

  static void captureApi(Throwable error, String method, String route, int status, String traceId) {
    if (expected(error)) return;
    send(
        () -> {
          var event = event(Operation.API, error);
          event.setTag("http.status_code", Integer.toString(status));
          // Both values come from server route metadata / the server-generated response, not URLs.
          String verb =
              Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS").contains(method)
                  ? method
                  : "OTHER";
          if (route != null) event.setTransaction(verb + " " + route);
          if (traceId != null && traceId.matches("[0-9a-f-]{36}"))
            event.setTag("trace_id", traceId);
          return event;
        });
  }

  private static void send(Supplier<SentryEvent> event) {
    try {
      if (!Sentry.isEnabled()) return;
      var hint = new Hint();
      // Keep our allowlisted data separate from mutable SDK scope enrichment.
      hint.set(SentryEventSanitizer.PAYLOAD, event.get());
      Sentry.captureEvent(new SentryEvent(), hint, scope -> scope.clear());
    } catch (RuntimeException ignored) {
      // Monitoring must never change an API response, retry outcome or transaction result.
    }
  }

  static SentryEvent event(Operation operation, Throwable error) {
    var event = new SentryEvent();
    event.setLevel(SentryLevel.ERROR);
    event.setTag("backend.operation", operation.name());
    event.setFingerprints(List.of("{{ default }}", operation.name()));
    String code =
        error instanceof CollectionFailure failure
            ? failure.code()
            : error instanceof ExportException failure
                ? failure.code()
                : error instanceof YouTubePlaylistClient.Failure failure ? failure.code() : null;
    if (code != null && code.matches("[A-Z][A-Z0-9_]{0,79}")) {
      event.setTag("error.code", code);
      event.setFingerprints(List.of("{{ default }}", operation.name(), code));
    }
    var exceptions = new ArrayList<SentryException>();
    var visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (var current = error;
        current != null && visited.add(current) && exceptions.size() < 8;
        current = current.getCause()) {
      var exception = new SentryException();
      exception.setType(current.getClass().getSimpleName());
      exception.setModule(current.getClass().getPackageName());
      exception.setValue("[Filtered]");
      var frames = new ArrayList<SentryStackFrame>();
      var stack = current.getStackTrace();
      for (int i = Math.min(stack.length, 80) - 1; i >= 0; i--) {
        var frame = new SentryStackFrame();
        frame.setModule(stack[i].getClassName());
        frame.setFunction(stack[i].getMethodName());
        frame.setFilename(stack[i].getFileName());
        if (stack[i].getLineNumber() >= 0) frame.setLineno(stack[i].getLineNumber());
        frame.setInApp(stack[i].getClassName().startsWith("com.stelody."));
        frames.add(frame);
      }
      exception.setStacktrace(new SentryStackTrace(frames));
      exceptions.add(exception);
    }
    if (exceptions.isEmpty()) {
      var exception = new SentryException();
      exception.setType("HttpServerError");
      exception.setValue("[Filtered]");
      exceptions.add(exception);
    }
    Collections.reverse(exceptions);
    event.setExceptions(exceptions);
    return event;
  }
}
