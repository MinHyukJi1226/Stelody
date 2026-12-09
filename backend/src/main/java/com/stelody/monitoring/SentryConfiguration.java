package com.stelody.monitoring;

import io.sentry.Sentry;
import io.sentry.SentryOptions;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Core SDK avoids automatic HTTP, security-user, SQL and logging instrumentation. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "stelody.monitoring.sentry-enabled", havingValue = "true")
public class SentryConfiguration {
  @Bean(destroyMethod = "close")
  AutoCloseable backendSentry(Environment environment) {
    Sentry.init(options(environment));
    return Sentry::close;
  }

  static SentryOptions options(Environment environment) {
    String dsn = environment.getProperty("stelody.monitoring.sentry-dsn", "");
    if (dsn.isBlank())
      throw new IllegalStateException("SENTRY_DSN is required when Sentry is enabled");
    var options = new SentryOptions();
    options.setDsn(dsn);
    options.setEnvironment(
        environment.getProperty("stelody.monitoring.environment", "development"));
    String release = environment.getProperty("stelody.monitoring.release", "");
    if (!release.isBlank()) options.setRelease(release);
    options.setEnableExternalConfiguration(false);
    options.setSendDefaultPii(false);
    options.setAttachServerName(false);
    options.setAttachThreads(false);
    options.setAttachStacktrace(false);
    options.setSendModules(false);
    options.setMaxRequestBodySize(SentryOptions.RequestSize.NONE);
    options.setMaxBreadcrumbs(0);
    options.setMaxAttachmentSize(0);
    options.setTracesSampleRate(0.0);
    options.setProfilesSampleRate(0.0);
    options.setTracePropagationTargets(List.of());
    options.getLogs().setEnabled(false);
    options.getMetrics().setEnabled(false);
    options.setEnableAutoSessionTracking(false);
    options.setEnableUncaughtExceptionHandler(false);
    options.setEnableShutdownHook(false);
    options.getIntegrations().clear();
    options.setMaxQueueSize(30);
    options.setSendClientReports(false);
    options.setConnectionTimeoutMillis(2000);
    options.setReadTimeoutMillis(2000);
    options.setShutdownTimeoutMillis(2000);
    options.setBeforeSend(new SentryEventSanitizer());
    return options;
  }
}
