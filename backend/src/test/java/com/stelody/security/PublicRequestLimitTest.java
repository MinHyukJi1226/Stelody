package com.stelody.security;

import static org.assertj.core.api.Assertions.*;

import com.stelody.auth.web.ApiProblems;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;

class PublicRequestLimitTest {
  final byte[] secret = new byte[32];
  final AtomicLong time = new AtomicLong();
  final Clock clock = Clock.fixed(Instant.ofEpochSecond(1796169600), ZoneOffset.UTC);
  final ApiProblems problems =
      new ApiProblems(tools.jackson.databind.json.JsonMapper.builder().build());

  PublicRequestLimit filter(boolean render, int capacity) {
    Arrays.fill(secret, (byte) 7);
    return new PublicRequestLimit(secret, render, problems, clock, time::get, capacity);
  }

  MockHttpServletRequest request(String path, String ip) {
    var request = new MockHttpServletRequest("GET", path);
    request.setRemoteAddr(ip);
    return request;
  }

  MockHttpServletResponse invoke(PublicRequestLimit filter, MockHttpServletRequest request)
      throws Exception {
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, (r, s) -> s.getWriter().write("handler"));
    return response;
  }

  @Test
  void authenticationRoutesShareThirtyRequestBudgetAndRecoverAfterWindow() throws Exception {
    var f = filter(false, 100);
    for (int n = 0; n < 30; n++)
      assertThat(
              invoke(
                      f,
                      request(
                          n % 2 == 0 ? "/api/v1/auth/csrf" : "/api/v1/auth/google", "127.0.0.1"))
                  .getStatus())
          .isEqualTo(200);
    var denied = invoke(f, request("/api/v1/auth/authorize/google", "127.0.0.1"));
    assertThat(denied.getStatus()).isEqualTo(429);
    assertThat(denied.getHeader("Retry-After")).isEqualTo("60");
    assertThat(denied.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    assertThat(denied.getHeader("X-Frame-Options")).isEqualTo("DENY");
    assertThat(denied.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(denied.getContentAsString())
        .contains("RATE_LIMIT_EXCEEDED")
        .doesNotContain("handler");
    time.set(59500);
    assertThat(invoke(f, request("/api/v1/auth/csrf", "127.0.0.1")).getHeader("Retry-After"))
        .isEqualTo("1");
    time.set(60000);
    assertThat(invoke(f, request("/api/v1/auth/csrf", "127.0.0.1")).getStatus()).isEqualTo(200);
  }

  @Test
  void catalogRoutesShare120RequestsButDifferentClientsAndAuthenticationAreIndependent()
      throws Exception {
    var f = filter(false, 100);
    for (int n = 0; n < 120; n++)
      assertThat(invoke(f, request("/api/v1/songs", "127.0.0.1")).getStatus()).isEqualTo(200);
    assertThat(invoke(f, request("/api/v1/members", "127.0.0.1")).getStatus()).isEqualTo(429);
    assertThat(invoke(f, request("/api/v1/songs", "127.0.0.2")).getStatus()).isEqualTo(200);
    assertThat(invoke(f, request("/api/v1/auth/csrf", "127.0.0.1")).getStatus()).isEqualTo(200);
  }

  @Test
  void containerDecodedPathSharesBudgetWithEncodedAliases() throws Exception {
    var f = filter(false, 100);
    for (int n = 0; n < 30; n++) invoke(f, request("/api/v1/auth/csrf", "127.0.0.1"));
    var encoded = request("/api/v1/auth/%63srf", "127.0.0.1");
    encoded.setServletPath("/api/v1/auth/csrf");
    assertThat(invoke(f, encoded).getStatus()).isEqualTo(429);
  }

  @Test
  void callbacksHealthWebhooksPrivateApisAndMutationsRemainOutsideLimit() throws Exception {
    var f = filter(false, 1);
    for (String path :
        List.of(
            "/actuator/health/liveness",
            "/api/v1/auth/callback/google",
            "/api/v1/me/youtube/callback",
            "/api/v1/integrations/youtube/push/a/b",
            "/api/v1/me")) {
      var r = request(path, "not-an-ip");
      assertThat(invoke(f, r).getContentAsString()).isEqualTo("handler");
    }
    var post = request("/api/v1/songs", "not-an-ip");
    post.setMethod("POST");
    assertThat(invoke(f, post).getContentAsString()).isEqualTo("handler");
  }

  @Test
  void spoofedForwardingHeadersCannotChangeLocalBudget() throws Exception {
    var f = filter(false, 100);
    for (int n = 0; n < 31; n++) {
      var r = request("/api/v1/auth/csrf", "127.0.0.1");
      r.addHeader("X-Forwarded-For", "192.0.2." + n);
      r.addHeader("CF-Connecting-IP", "192.0.2." + n);
      assertThat(invoke(f, r).getStatus()).isEqualTo(n < 30 ? 200 : 429);
    }
  }

  MockHttpServletRequest signed(String ip, String timestamp) {
    var r = request("/api/v1/songs", "127.0.0.1");
    r.addHeader("X-Stelody-Client-IP", ip);
    r.addHeader("X-Stelody-Client-Time", timestamp);
    r.addHeader(
        "X-Stelody-Client-Signature",
        HexFormat.of()
            .formatHex(
                PublicRequestLimit.sign(
                    secret, "v1\n" + timestamp + "\n" + ip + "\nGET\n/api/v1/songs")));
    return r;
  }

  @Test
  void signedProxyIdentityIsBoundToTimeMethodPathAndIp() throws Exception {
    var f = filter(true, 100);
    assertThat(f.client(signed("203.0.113.7", "1796169600"))).isEqualTo("203.0.113.7");
    var r = signed("203.0.113.7", "1796169600");
    r.setRequestURI("/api/v1/members");
    assertThatThrownBy(() -> f.client(r)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> f.client(signed("203.0.113.7", "1796169539")))
        .isInstanceOf(IllegalArgumentException.class);
    var duplicate = signed("203.0.113.7", "1796169600");
    duplicate.addHeader("X-Stelody-Client-IP", "192.0.2.1");
    assertThat(invoke(f, duplicate).getStatus()).isEqualTo(400);
  }

  @Test
  void renderUsesOnlyPlatformCloudflareHeaderForUnsignedDirectTraffic() {
    var f = filter(true, 100);
    var r = request("/api/v1/songs", "10.0.0.1");
    r.addHeader("CF-Connecting-IP", "203.0.113.8");
    r.addHeader("X-Forwarded-For", "192.0.2.1");
    assertThat(f.client(r)).isEqualTo("203.0.113.8");
    r.addHeader("CF-Connecting-IP", "192.0.2.1");
    assertThatThrownBy(() -> f.client(r)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void activeClientsAreNotEvictedAtCapacityAndExpiredEntriesAreReclaimed() throws Exception {
    var f = filter(false, 1);
    assertThat(invoke(f, request("/api/v1/songs", "127.0.0.1")).getStatus()).isEqualTo(200);
    assertThat(invoke(f, request("/api/v1/songs", "127.0.0.2")).getStatus()).isEqualTo(429);
    time.set(60000);
    assertThat(invoke(f, request("/api/v1/songs", "127.0.0.2")).getStatus()).isEqualTo(200);
  }

  @Test
  void concurrentRequestsCannotOverrunBudget() throws Exception {
    var f = filter(false, 100);
    var allowed = new AtomicInteger();
    try (var executor = java.util.concurrent.Executors.newFixedThreadPool(8)) {
      var tasks = new ArrayList<java.util.concurrent.Future<?>>();
      for (int n = 0; n < 100; n++)
        tasks.add(
            executor.submit(
                () -> {
                  try {
                    if (invoke(f, request("/api/v1/auth/csrf", "127.0.0.1")).getStatus() == 200)
                      allowed.incrementAndGet();
                  } catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                }));
      for (var task : tasks) task.get();
    }
    assertThat(allowed.get()).isEqualTo(30);
  }
}
