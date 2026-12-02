package com.stelody.security;

import com.stelody.auth.web.ApiProblems;
import java.util.Base64;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

@Configuration
public class PublicRequestLimitConfiguration {
  @Bean
  FilterRegistrationBean<PublicRequestLimit> publicRequestLimit(
      Environment env, ApiProblems problems) {
    boolean render =
        env.matchesProfiles("render") && env.getProperty("RENDER", Boolean.class, false);
    boolean enabled =
        env.getProperty(
            "stelody.security.request-limit.enabled", Boolean.class, !env.matchesProfiles("test"));
    String configured = env.getProperty("PROXY_IDENTITY_SECRET", "");
    byte[] key;
    try {
      key = configured.isBlank() ? new byte[0] : Base64.getDecoder().decode(configured);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid proxy identity key");
    }
    if ((enabled && render || key.length != 0) && key.length != 32)
      throw new IllegalArgumentException(
          "Configure a base64-encoded 32-byte PROXY_IDENTITY_SECRET");
    var registration = new FilterRegistrationBean<>(new PublicRequestLimit(key, render, problems));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
    registration.setEnabled(enabled);
    return registration;
  }
}
