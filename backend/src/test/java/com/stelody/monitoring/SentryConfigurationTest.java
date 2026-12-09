package com.stelody.monitoring;

import static org.assertj.core.api.Assertions.*;

import io.sentry.SentryOptions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SentryConfigurationTest {
  private final ApplicationContextRunner context =
      new ApplicationContextRunner().withUserConfiguration(SentryConfiguration.class);

  @Test
  void defaultAndExplicitlyDisabledContextsNeedNoDsn() {
    context.run(application -> assertThat(application).doesNotHaveBean("backendSentry"));
    context
        .withPropertyValues("stelody.monitoring.sentry-enabled=false")
        .run(application -> assertThat(application).doesNotHaveBean("backendSentry"));
  }

  @Test
  void enabledWithoutDsnFailsClearlyWithoutPrintingConfigurationValues() {
    context
        .withPropertyValues("stelody.monitoring.sentry-enabled=true")
        .run(
            application ->
                assertThat(application.getStartupFailure())
                    .hasRootCauseMessage("SENTRY_DSN is required when Sentry is enabled"));
  }

  @Test
  void errorsOnlyOptionsDisableAutomaticDataCollectionAndBoundQueue() {
    var options = SentryConfiguration.options(SentryTestSupport.environment());
    assertThat(options.getEnvironment()).isEqualTo("development");
    assertThat(options.getRelease()).isEqualTo("backend-test-release");
    assertThat(options.isSendDefaultPii()).isFalse();
    assertThat(options.isAttachServerName()).isFalse();
    assertThat(options.isAttachThreads()).isFalse();
    assertThat(options.isEnableExternalConfiguration()).isFalse();
    assertThat(options.getMaxRequestBodySize()).isEqualTo(SentryOptions.RequestSize.NONE);
    assertThat(options.getMaxBreadcrumbs()).isZero();
    assertThat(options.getMaxAttachmentSize()).isZero();
    assertThat(options.getIntegrations()).isEmpty();
    assertThat(options.getTracesSampleRate()).isZero();
    assertThat(options.getProfilesSampleRate()).isZero();
    assertThat(options.getTracePropagationTargets()).isEmpty();
    assertThat(options.getLogs().isEnabled()).isFalse();
    assertThat(options.getMetrics().isEnabled()).isFalse();
    assertThat(options.getCacheDirPath()).isNull();
    assertThat(options.getMaxQueueSize()).isEqualTo(30);
  }
}
