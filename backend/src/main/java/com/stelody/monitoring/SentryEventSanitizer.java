package com.stelody.monitoring;

import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryStackFrame;
import io.sentry.protocol.SentryStackTrace;
import java.util.ArrayList;
import java.util.List;

/** Allowlist again after SDK scope/enrichment, immediately before transport. */
final class SentryEventSanitizer implements SentryOptions.BeforeSendCallback {
  static final String PAYLOAD = SentryEventSanitizer.class.getName() + ".payload";

  @Override
  public SentryEvent execute(SentryEvent original, Hint hint) {
    var payload = hint.getAs(PAYLOAD, SentryEvent.class);
    if (payload == null) return null;
    String operation = payload.getTag("backend.operation");
    try {
      BackendErrors.Operation.valueOf(operation == null ? "" : operation);
    } catch (IllegalArgumentException ignored) {
      return null;
    }
    var clean = new SentryEvent(original.getTimestamp());
    clean.setEventId(original.getEventId());
    clean.setLevel(payload.getLevel());
    clean.setRelease(original.getRelease());
    clean.setEnvironment(original.getEnvironment());
    clean.setPlatform("java");
    clean.setTag("backend.operation", operation);
    // Only BackendErrors creates these values; do not copy request headers, URL or scope tags.
    clean.setTransaction(payload.getTransaction());
    clean.setFingerprints(payload.getFingerprints());
    for (String tag : List.of("http.status_code", "trace_id", "error.code")) {
      if (payload.getTag(tag) != null) clean.setTag(tag, payload.getTag(tag));
    }
    var exceptions = new ArrayList<SentryException>();
    if (payload.getExceptions() != null) {
      for (var source : payload.getExceptions()) {
        var exception = new SentryException();
        exception.setType(source.getType());
        exception.setModule(source.getModule());
        exception.setValue("[Filtered]");
        if (source.getStacktrace() != null && source.getStacktrace().getFrames() != null) {
          var frames = new ArrayList<SentryStackFrame>();
          for (var value : source.getStacktrace().getFrames()) {
            var frame = new SentryStackFrame();
            frame.setModule(value.getModule());
            frame.setFunction(value.getFunction());
            frame.setFilename(value.getFilename());
            frame.setLineno(value.getLineno());
            frame.setInApp(value.isInApp());
            frames.add(frame);
          }
          exception.setStacktrace(new SentryStackTrace(frames));
        }
        exceptions.add(exception);
      }
    }
    clean.setExceptions(exceptions);
    return clean;
  }
}
