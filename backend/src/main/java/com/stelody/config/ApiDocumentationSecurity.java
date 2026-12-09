package com.stelody.config;

import com.stelody.auth.service.PersistentLoginService;
import com.stelody.auth.web.AccountSessionFilter;
import com.stelody.auth.web.ApiProblems;
import com.stelody.user.service.AccountService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.session.FindByIndexNameSessionRepository;

@Configuration
public class ApiDocumentationSecurity {
  @Bean
  @Order(0)
  SecurityFilterChain documentationSecurity(
      HttpSecurity http,
      Environment env,
      ApiProblems problems,
      AccountService accounts,
      PersistentLoginService persistent,
      ObjectProvider<FindByIndexNameSessionRepository<?>> sessions)
      throws Exception {
    boolean documentationProfile =
        env.acceptsProfiles(Profiles.of("local | development | test | prod"));
    boolean specification =
        documentationProfile && env.getProperty("springdoc.api-docs.enabled", Boolean.class, false);
    boolean ui =
        specification && env.getProperty("springdoc.swagger-ui.enabled", Boolean.class, false);
    boolean production = env.matchesProfiles("prod", "render");
    http.addFilterAfter(
        new AccountSessionFilter(accounts, problems, sessions, persistent),
        SecurityContextHolderFilter.class);
    http.securityMatcher(
            "/v3/api-docs",
            "/v3/api-docs/**",
            "/v3/api-docs.yaml",
            "/swagger-ui.html",
            "/swagger-ui/**")
        .authorizeHttpRequests(
            auth -> {
              if (specification) {
                var rule =
                    auth.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml");
                if (production) rule.hasRole("ADMIN");
                else rule.permitAll();
              }
              if (ui) {
                var rule =
                    auth.requestMatchers(
                        HttpMethod.GET,
                        "/v3/api-docs/swagger-config",
                        "/swagger-ui.html",
                        "/swagger-ui/**");
                if (production) rule.hasRole("ADMIN");
                else rule.permitAll();
              }
              auth.anyRequest().denyAll();
            })
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(cache -> cache.requestCache(new NullRequestCache()))
        .exceptionHandling(
            errors ->
                errors
                    .authenticationEntryPoint(
                        (request, response, exception) ->
                            problems.write(
                                request, response, 401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다"))
                    .accessDeniedHandler(
                        (request, response, exception) ->
                            problems.write(
                                request, response, 403, "ACCESS_DENIED", "요청을 허용할 수 없습니다")));
    return http.build();
  }
}
