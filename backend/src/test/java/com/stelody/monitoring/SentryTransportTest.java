package com.stelody.monitoring;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.sentry.Sentry;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SentryTransportTest {
  @Test
  void enabledContextSendsSanitizedEnvelopeOverRealHttpAndClosesSdk() throws Exception {
    var server = new WireMockServer(0);
    server.start();
    server.stubFor(post(urlEqualTo("/api/1/envelope/")).willReturn(okJson("{}")));
    try {
      new ApplicationContextRunner()
          .withUserConfiguration(SentryConfiguration.class)
          .withPropertyValues(
              "stelody.monitoring.sentry-enabled=true",
              "stelody.monitoring.sentry-dsn=http://public@localhost:" + server.port() + "/1",
              "stelody.monitoring.environment=development",
              "stelody.monitoring.release=backend-test-release")
          .run(
              application -> {
                assertThat(application).hasNotFailed().hasBean("backendSentry");
                BackendErrors.capture(
                    BackendErrors.Operation.COLLECTION_SETUP,
                    new IllegalStateException("PRIVATE_HTTP_PAYLOAD"));
                Sentry.flush(5000);
                server.verify(1, postRequestedFor(urlEqualTo("/api/1/envelope/")));
                var request = server.getAllServeEvents().getFirst().getRequest();
                byte[] body = request.getBody();
                if (body.length > 2 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                  try (var gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                    body = gzip.readAllBytes();
                  }
                }
                assertThat(new String(body, StandardCharsets.UTF_8))
                    .contains("COLLECTION_SETUP", "IllegalStateException", "backend-test-release")
                    .doesNotContain(
                        "PRIVATE_HTTP_PAYLOAD", "\"request\"", "\"user\"", "\"server_name\"");
              });
      assertThat(Sentry.isEnabled()).isFalse();
    } finally {
      Sentry.close();
      server.stop();
    }
  }
}
