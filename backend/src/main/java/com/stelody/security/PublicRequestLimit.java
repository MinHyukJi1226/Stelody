package com.stelody.security;

import com.stelody.auth.web.ApiProblems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import java.util.function.LongSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bounded per-process limits; no database lookup, raw IP storage or forwarding-header trust. */
public final class PublicRequestLimit extends OncePerRequestFilter {
  private record Window(long expires, int count) {}

  private final Map<String, Window> windows = new HashMap<>();
  private final byte[] secret;
  private final byte[] salt = new byte[32];
  private final boolean render;
  private final ApiProblems problems;
  private final Clock clock;
  private final LongSupplier time;
  private final int capacity;

  public PublicRequestLimit(byte[] secret, boolean render, ApiProblems problems) {
    this(secret, render, problems, Clock.systemUTC(), () -> System.nanoTime() / 1_000_000, 10000);
  }

  PublicRequestLimit(
      byte[] secret,
      boolean render,
      ApiProblems problems,
      Clock clock,
      LongSupplier time,
      int capacity) {
    this.secret = secret.clone();
    this.render = render;
    this.problems = problems;
    this.clock = clock;
    this.time = time;
    this.capacity = capacity;
    new java.security.SecureRandom().nextBytes(salt);
  }

  public static int limit(String method, String path) {
    if (!"GET".equals(method)) return 0;
    if (Set.of("/api/v1/auth/csrf", "/api/v1/auth/google", "/api/v1/auth/authorize/google")
        .contains(path)) return 30;
    if (Set.of(
                "/api/v1/songs",
                "/api/v1/members",
                "/api/v1/songs/groups",
                "/api/v1/songs/trending",
                "/api/v1/songs/milestones",
                "/api/v1/songs/upcoming",
                "/api/v1/songs/recommendations",
                "/api/v1/songs/years")
            .contains(path)
        || path.matches("/api/v1/(members|songs/groups)/[^/]+/songs")) return 120;
    return 0;
  }

  private static String path(HttpServletRequest request) {
    // Container-decoded mapping path prevents percent-encoded aliases bypassing the same handler.
    String servlet = request.getServletPath();
    return servlet == null || servlet.isEmpty() ? request.getRequestURI() : servlet;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return limit(request.getMethod(), path(request)) == 0;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    // Rejections return before Spring Security, so retain its basic response protections here.
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-Frame-Options", "DENY");
    String ip;
    try {
      ip = client(request);
    } catch (IllegalArgumentException e) {
      problems.write(request, response, 400, "INVALID_CLIENT_IDENTITY", "요청 출처를 확인하지 못했습니다");
      return;
    }
    int limit = limit(request.getMethod(), path(request));
    long retry = acquire(key(ip, limit), limit);
    if (retry > 0) {
      response.setHeader("Retry-After", Long.toString(retry));
      problems.write(request, response, 429, "RATE_LIMIT_EXCEEDED", "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요");
      return;
    }
    chain.doFilter(request, response);
  }

  private synchronized long acquire(String key, int limit) {
    long now = time.getAsLong();
    Window w = windows.get(key);
    if (w == null || w.expires <= now) {
      if (windows.size() >= capacity) windows.values().removeIf(v -> v.expires <= now);
      if (w == null && windows.size() >= capacity) return 60;
      windows.put(key, new Window(now + 60000, 1));
      return 0;
    }
    if (w.count >= limit) return Math.max(1, (w.expires - now + 999) / 1000);
    windows.put(key, new Window(w.expires, w.count + 1));
    return 0;
  }

  String client(HttpServletRequest r) {
    boolean signed =
        r.getHeader("X-Stelody-Client-Signature") != null
            || r.getHeader("X-Stelody-Client-IP") != null
            || r.getHeader("X-Stelody-Client-Time") != null;
    if (signed) {
      String ip = single(r, "X-Stelody-Client-IP");
      String timestamp = single(r, "X-Stelody-Client-Time");
      String signature = single(r, "X-Stelody-Client-Signature");
      if (secret.length < 32
          || !timestamp.matches("[0-9]{10}")
          || Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp)) > 60
          || !signature.matches("[0-9a-f]{64}")) throw invalid();
      String canonical = numeric(ip);
      String message =
          "v1\n" + timestamp + "\n" + ip + "\n" + r.getMethod() + "\n" + r.getRequestURI();
      if (!MessageDigest.isEqual(sign(secret, message), HexFormat.of().parseHex(signature)))
        throw invalid();
      return canonical;
    }
    // Enabled only on Render's platform-managed Cloudflare ingress, never on a local/direct server.
    return numeric(render ? single(r, "CF-Connecting-IP") : r.getRemoteAddr());
  }

  static String numeric(String ip) {
    if (ip == null
        || ip.length() > 45
        || !ip.matches("[0-9a-fA-F:.]+")
        || (!ip.contains(":") && !ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) throw invalid();
    try {
      return InetAddress.getByName(ip).getHostAddress();
    } catch (Exception e) {
      throw invalid();
    }
  }

  static byte[] sign(byte[] secret, String text) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException("HMAC unavailable");
    }
  }

  private String key(String ip, int limit) {
    return limit + ":" + HexFormat.of().formatHex(sign(salt, ip));
  }

  private static String single(HttpServletRequest r, String name) {
    var values = Collections.list(r.getHeaders(name));
    if (values.size() != 1) throw invalid();
    return values.getFirst();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid client identity");
  }
}
