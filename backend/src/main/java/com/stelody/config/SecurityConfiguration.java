package com.stelody.config;

import com.stelody.auth.domain.ReauthenticationReturn;
import com.stelody.auth.service.GoogleOidcUserService;
import com.stelody.auth.web.AccountSessionFilter;
import com.stelody.auth.web.ApiProblems;
import com.stelody.auth.web.GoogleLoginClients;
import com.stelody.auth.web.LocalLoginCallbackFilter;
import com.stelody.auth.web.LoginHandlers;
import com.stelody.auth.web.LoginReturnFilter;
import com.stelody.auth.web.ReauthenticationCallbackFilter;
import com.stelody.auth.web.ReauthenticationClients;
import com.stelody.auth.web.ReauthenticationRedirects;
import com.stelody.auth.web.ReauthenticationRequests;
import com.stelody.user.service.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.session.FindByIndexNameSessionRepository;

@Configuration
public class SecurityConfiguration {
  @Bean
  @org.springframework.core.annotation.Order(1)
  SecurityFilterChain withdrawalResultSecurity(HttpSecurity http, ApiProblems problems)
      throws Exception {
    http.securityMatcher("/api/v1/withdrawal-requests/**")
        .addFilterBefore(
            new com.stelody.user.web.WithdrawalResultRequestFilter(),
            SecurityContextHolderFilter.class)
        // Even anonymous authentication details read the SESSION cookie; this chain uses only a
        // receipt token.
        .anonymous(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(HttpMethod.GET, "/api/v1/withdrawal-requests/{id}")
                    .permitAll()
                    .anyRequest()
                    .denyAll())
        .sessionManagement(AbstractHttpConfigurer::disable)
        .securityContext(
            s ->
                s.securityContextRepository(
                    new org.springframework.security.web.context.NullSecurityContextRepository()))
        .requestCache(AbstractHttpConfigurer::disable)
        .csrf(AbstractHttpConfigurer::disable)
        .exceptionHandling(
            e ->
                e.accessDeniedHandler(
                    (r, s, x) -> problems.write(r, s, 403, "ACCESS_DENIED", "접근할 수 없습니다")));
    return http.build();
  }

  @Bean
  UserDetailsService userDetailsService() {
    return username -> {
      throw new UsernameNotFoundException("Password login is disabled");
    };
  }

  @Bean
  @org.springframework.core.annotation.Order(2)
  SecurityFilterChain youtubePushSecurity(HttpSecurity http) throws Exception {
    http.securityMatcher("/api/v1/integrations/youtube/push/**")
        .addFilterBefore(
            new com.stelody.collector.push.YouTubePushRequestFilter(),
            SecurityContextHolderFilter.class)
        .anonymous(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        HttpMethod.GET, com.stelody.collector.push.YouTubePushSettings.PATH)
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.POST, com.stelody.collector.push.YouTubePushSettings.PATH)
                    .permitAll()
                    .anyRequest()
                    .denyAll())
        .sessionManagement(AbstractHttpConfigurer::disable)
        .securityContext(
            s ->
                s.securityContextRepository(
                    new org.springframework.security.web.context.NullSecurityContextRepository()))
        .requestCache(AbstractHttpConfigurer::disable)
        // This server-to-server endpoint authenticates content with HMAC; browser APIs retain CSRF.
        .csrf(AbstractHttpConfigurer::disable);
    return http.build();
  }

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      ApiProblems problems,
      AccountService accounts,
      LoginHandlers handlers,
      com.stelody.auth.service.PersistentLoginService persistent,
      GoogleLoginClients loginClients,
      ReauthenticationClients reauthClients,
      ReauthenticationRedirects reauthRedirects,
      GoogleOidcUserService googleUsers,
      ReauthenticationRequests reauthenticationRequests,
      ObjectProvider<ClientRegistrationRepository> clients,
      ObjectProvider<FindByIndexNameSessionRepository<?>> sessions)
      throws Exception {
    http.authorizeHttpRequests(
            authorize ->
                authorize
                    .requestMatchers(
                        HttpMethod.GET,
                        "/actuator/health",
                        "/actuator/health/liveness",
                        "/actuator/health/readiness",
                        "/api/v1/auth/csrf",
                        "/api/v1/auth/google",
                        "/api/v1/auth/authorize/google",
                        "/api/v1/auth/callback/google",
                        ReauthenticationReturn.CALLBACK,
                        ReauthenticationReturn.LOCAL_CALLBACK,
                        "/api/v1/me/youtube/callback",
                        "/api/v1/me/youtube/callback/local",
                        "/api/v1/songs",
                        "/api/v1/songs/trending",
                        "/api/v1/songs/milestones",
                        "/api/v1/songs/upcoming",
                        "/api/v1/songs/recommendations",
                        "/api/v1/songs/years",
                        "/api/v1/songs/groups",
                        "/api/v1/songs/groups/{groupId}/songs",
                        "/api/v1/songs/{id}",
                        "/api/v1/songs/by-youtube/{youtubeId}",
                        "/api/v1/songs/{id}/views",
                        "/api/v1/songs/{id}/milestones",
                        "/api/v1/members",
                        "/api/v1/members/{id}",
                        "/api/v1/members/by-slug/{slug}",
                        "/api/v1/members/{id}/songs")
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/me",
                        "/api/v1/me/withdrawal-confirmation",
                        "/api/v1/me/favorites",
                        "/api/v1/me/favorites/{songId}")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/v1/me/reauthentications",
                        "/api/v1/me/withdrawal-requests")
                    .authenticated()
                    .requestMatchers(HttpMethod.DELETE, "/api/v1/me")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.GET, "/api/v1/admin/reviews", "/api/v1/admin/reviews/{id}")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PATCH, "/api/v1/admin/reviews/{id}")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/v1/admin/reviews/completion")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/admin/collection-rules",
                        "/api/v1/admin/collection-rules/audit")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/admin/cover-auto-publication",
                        "/api/v1/admin/cover-auto-publication/registrations",
                        "/api/v1/admin/cover-auto-publication/audit")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PUT, "/api/v1/admin/cover-auto-publication")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PUT, "/api/v1/admin/collection-rules")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/v1/admin/collection-rules/preview")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/admin/special-event-reviews",
                        "/api/v1/admin/special-event-reviews/{id}",
                        "/api/v1/admin/special-event-reviews/{id}/audit")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PATCH, "/api/v1/admin/special-event-reviews/{id}")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.POST, "/api/v1/admin/songs/{id}/special-event-review")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/admin/collection-status",
                        "/api/v1/admin/inbox",
                        "/api/v1/admin/collection-failures",
                        "/api/v1/admin/collection-runs",
                        "/api/v1/admin/collection-runs/{kind}/{id}",
                        "/api/v1/admin/collection-retries/{id}")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.POST, "/api/v1/admin/collection-runs/{kind}/{id}/retries")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/admin/members",
                        "/api/v1/admin/members/{id}",
                        "/api/v1/admin/members/{id}/audit",
                        "/api/v1/admin/artist-registrations/{requestId}",
                        "/api/v1/admin/artists",
                        "/api/v1/admin/artists/{id}",
                        "/api/v1/admin/artists/{id}/audit",
                        "/api/v1/admin/works",
                        "/api/v1/admin/works/{id}",
                        "/api/v1/admin/works/{id}/audit",
                        "/api/v1/admin/songs",
                        "/api/v1/admin/songs/{id}",
                        "/api/v1/admin/songs/{id}/audit",
                        "/api/v1/admin/channels",
                        "/api/v1/admin/channels/{id}",
                        "/api/v1/admin/channels/{id}/audit",
                        "/api/v1/admin/videos/{id}/audit",
                        "/api/v1/admin/reviews/{id}/audit")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/v1/admin/members",
                        "/api/v1/admin/artists",
                        "/api/v1/admin/works",
                        "/api/v1/admin/channels",
                        "/api/v1/admin/songs",
                        "/api/v1/admin/songs/{id}/videos",
                        "/api/v1/admin/reviews/{id}/registration")
                    .hasRole("ADMIN")
                    .requestMatchers(
                        HttpMethod.PUT,
                        "/api/v1/admin/members/{id}",
                        "/api/v1/admin/artists/{id}",
                        "/api/v1/admin/works/{id}",
                        "/api/v1/admin/channels/{id}",
                        "/api/v1/admin/songs/{id}",
                        "/api/v1/admin/songs/{id}/videos/{videoId}")
                    .hasRole("ADMIN")
                    .requestMatchers(HttpMethod.PUT, "/api/v1/me/favorites/{songId}")
                    .authenticated()
                    .requestMatchers(HttpMethod.DELETE, "/api/v1/me/favorites/{songId}")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/me/playlists",
                        "/api/v1/me/playlists/{id}",
                        "/api/v1/me/playlists/by-public-id/{publicId}",
                        "/api/v1/me/playlists/{id}/items")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.POST, "/api/v1/me/playlists", "/api/v1/me/playlists/{id}/items")
                    .authenticated()
                    .requestMatchers(HttpMethod.PATCH, "/api/v1/me/playlists/{id}")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.DELETE,
                        "/api/v1/me/playlists/{id}",
                        "/api/v1/me/playlists/{id}/items/{itemId}")
                    .authenticated()
                    .requestMatchers(HttpMethod.PUT, "/api/v1/me/playlists/{id}/order")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/me/youtube/connection",
                        "/api/v1/me/youtube-exports/{id}")
                    .authenticated()
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/v1/me/youtube/authorizations",
                        "/api/v1/me/playlists/{id}/youtube-exports",
                        "/api/v1/me/youtube-exports/{id}/retry",
                        "/api/v1/me/youtube-exports/{id}/cancel")
                    .authenticated()
                    .requestMatchers(HttpMethod.DELETE, "/api/v1/me/youtube/connection")
                    .authenticated()
                    .anyRequest()
                    .denyAll())
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .requestCache(cache -> cache.requestCache(new NullRequestCache()))
        .addFilterBefore(
            new LoginReturnFilter(problems, loginClients),
            OAuth2AuthorizationRequestRedirectFilter.class)
        .addFilterBefore(
            new ReauthenticationCallbackFilter(
                reauthenticationRequests, reauthClients, reauthRedirects),
            OAuth2LoginAuthenticationFilter.class)
        .addFilterBefore(
            new LocalLoginCallbackFilter(reauthenticationRequests),
            OAuth2LoginAuthenticationFilter.class)
        .addFilterAfter(
            new AccountSessionFilter(accounts, problems, sessions, persistent),
            SecurityContextHolderFilter.class)
        .logout(
            logout ->
                logout
                    .logoutUrl("/api/v1/auth/logout")
                    .addLogoutHandler(
                        (request, response, auth) -> {
                          try {
                            persistent.revoke(request, response);
                          } catch (org.springframework.dao.DataAccessException
                              | org.springframework.transaction.TransactionException e) {
                            request.setAttribute("persistentLogoutFailed", true);
                          }
                        })
                    .invalidateHttpSession(true)
                    .clearAuthentication(true)
                    .deleteCookies("SESSION")
                    .logoutSuccessHandler(
                        (request, response, auth) -> {
                          if (Boolean.TRUE.equals(request.getAttribute("persistentLogoutFailed")))
                            problems.write(
                                request,
                                response,
                                503,
                                "LOGIN_STORAGE_UNAVAILABLE",
                                "로그아웃을 완료하지 못했습니다. 다시 시도해 주세요");
                          else response.setStatus(204);
                        }))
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
    if (clients.getIfAvailable() != null) {
      var resolver = loginClients.resolver(clients.getObject());
      http.oauth2Login(
          oauth ->
              oauth
                  .clientRegistrationRepository(clients.getObject())
                  .authorizedClientRepository(new DiscardAuthorizedClients())
                  .loginPage("/api/v1/auth/google")
                  .authorizationEndpoint(
                      endpoint ->
                          endpoint
                              .authorizationRequestResolver(resolver)
                              .authorizationRequestRepository(reauthenticationRequests))
                  .redirectionEndpoint(endpoint -> endpoint.baseUri("/api/v1/auth/callback/*"))
                  .userInfoEndpoint(endpoint -> endpoint.oidcUserService(googleUsers))
                  .successHandler(handlers::success)
                  .failureHandler(handlers::failure));
    }
    return http.build();
  }

  // Login needs no long-lived Google access. YouTube authorization will have its own storage.
  private static class DiscardAuthorizedClients implements OAuth2AuthorizedClientRepository {
    @Override
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
        String id, Authentication auth, HttpServletRequest request) {
      return null;
    }

    @Override
    public void saveAuthorizedClient(
        OAuth2AuthorizedClient client,
        Authentication auth,
        HttpServletRequest request,
        HttpServletResponse response) {}

    @Override
    public void removeAuthorizedClient(
        String id, Authentication auth, HttpServletRequest request, HttpServletResponse response) {}
  }
}
