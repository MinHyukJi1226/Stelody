package com.stelody.security;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PublicRequestLimitConfigurationTest {
  final com.stelody.auth.web.ApiProblems problems =
      new com.stelody.auth.web.ApiProblems(
          tools.jackson.databind.json.JsonMapper.builder().build());
  final PublicRequestLimitConfiguration config = new PublicRequestLimitConfiguration();

  @Test
  void renderCannotStartWithMissingOrWeakProxyKey() {
    var env = new MockEnvironment().withProperty("RENDER", "true");
    env.setActiveProfiles("prod", "render");
    assertThatThrownBy(() -> config.publicRequestLimit(env, problems))
        .isInstanceOf(IllegalArgumentException.class);
    env.setProperty(
        "PROXY_IDENTITY_SECRET", java.util.Base64.getEncoder().encodeToString(new byte[16]));
    assertThatThrownBy(() -> config.publicRequestLimit(env, problems))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void validRenderKeyEnablesEarlyFilterAndTestProfileDefaultsOff() {
    var env =
        new MockEnvironment()
            .withProperty("RENDER", "true")
            .withProperty(
                "PROXY_IDENTITY_SECRET",
                java.util.Base64.getEncoder().encodeToString(new byte[32]));
    env.setActiveProfiles("prod", "render");
    var registration = config.publicRequestLimit(env, problems);
    assertThat(registration.isEnabled()).isTrue();
    assertThat(registration.getOrder())
        .isLessThan(org.springframework.session.web.http.SessionRepositoryFilter.DEFAULT_ORDER);
    var test = new MockEnvironment();
    test.setActiveProfiles("test");
    assertThat(config.publicRequestLimit(test, problems).isEnabled()).isFalse();
  }
}
