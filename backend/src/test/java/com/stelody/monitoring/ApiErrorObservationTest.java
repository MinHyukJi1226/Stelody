package com.stelody.monitoring;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.stelody.auth.web.ApiProblems;
import io.sentry.Sentry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;

class ApiErrorObservationTest extends SentryTestSupport {
  private final WebApplicationContextRunner context =
      new WebApplicationContextRunner()
          .withUserConfiguration(MvcConfiguration.class, ApiErrorObservation.class);

  @Test
  void handledStorageFailureKeepsExistingResponseAndCapturesOriginalStackOnce() {
    context.run(
        application -> {
          mvc(application.getSourceApplicationContext())
              .perform(
                  get("/api/v1/test/PRIVATE_PATH/storage")
                      .queryParam("code", "PRIVATE_OAUTH")
                      .header("Authorization", "Bearer PRIVATE_HEADER")
                      .header("Cookie", "PRIVATE_COOKIE"))
              .andExpect(status().isServiceUnavailable())
              .andExpect(jsonPath("code").value("TEST_STORAGE_UNAVAILABLE"))
              .andExpect(header().exists("X-Trace-Id"));
          assertThat(events())
              .singleElement()
              .satisfies(
                  event -> {
                    assertThat(event.getTransaction()).isEqualTo("GET /api/v1/test/{id}/storage");
                    assertThat(event.getTag("http.status_code")).isEqualTo("503");
                    assertThat(event.getTag("trace_id")).isNotBlank();
                    assertThat(event.getExceptions().getFirst().getType())
                        .isEqualTo("StorageFailure");
                  });
          assertThat(serialized()).doesNotContain("PRIVATE_");
        });
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404, 409, 429})
  void expectedClientResponsesAreUnchangedAndNotReported(int code) {
    context.run(
        application -> {
          mvc(application.getSourceApplicationContext())
              .perform(get("/api/v1/test/status/" + code))
              .andExpect(status().is(code));
          assertThat(events()).isEmpty();
        });
  }

  @Test
  void handledBusinessExceptionIsNotReported() {
    context.run(
        application -> {
          mvc(application.getSourceApplicationContext())
              .perform(get("/api/v1/test/conflict"))
              .andExpect(status().isConflict());
          assertThat(events()).isEmpty();
        });
  }

  @Test
  void unhandledExceptionIsRethrownAndContainerErrorDispatchIsNotDuplicated() throws Exception {
    var request = new MockHttpServletRequest("GET", "/api/v1/test/PRIVATE_PATH");
    var response = new MockHttpServletResponse();
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/test/{id}");
    var original =
        new ServletException("PRIVATE_ERROR", new IllegalStateException("PRIVATE_CAUSE"));
    var filter = new ApiErrorObservation.ObservationFilter();
    assertThatThrownBy(
            () ->
                filter.doFilter(
                    request,
                    response,
                    (req, res) -> {
                      throw original;
                    }))
        .isSameAs(original);
    request.setDispatcherType(DispatcherType.ERROR);
    response.setStatus(500);
    filter.doFilter(request, response, (req, res) -> {});
    assertThat(events()).hasSize(1);
    assertThat(serialized()).doesNotContain("PRIVATE_");
  }

  @Test
  void asyncInitialDispatchDefersReportingUntilFinalDispatch() throws Exception {
    var request = new MockHttpServletRequest("GET", "/api/v1/test/PRIVATE_PATH");
    request.setAsyncSupported(true);
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/test/{id}");
    var response = new MockHttpServletResponse();
    var filter = new ApiErrorObservation.ObservationFilter();
    filter.doFilter(request, response, (req, res) -> request.startAsync());
    assertThat(events()).isEmpty();
    request.setAsyncStarted(false);
    request.setDispatcherType(DispatcherType.ASYNC);
    filter.doFilter(request, response, (req, res) -> response.setStatus(503));
    assertThat(events())
        .singleElement()
        .satisfies(event -> assertThat(event.getTransaction()).isEqualTo("GET /api/v1/test/{id}"));
  }

  @Test
  void missingRouteDoesNotFallBackToRawUrlOrScopeTransaction() throws Exception {
    Sentry.configureScope(scope -> scope.setTransaction("PRIVATE_SCOPE"));
    var request = new MockHttpServletRequest("GET", "/api/v1/token/PRIVATE_PATH");
    var response = new MockHttpServletResponse();
    new ApiErrorObservation.ObservationFilter()
        .doFilter(request, response, (req, res) -> response.setStatus(500));
    assertThat(events())
        .singleElement()
        .satisfies(event -> assertThat(event.getTransaction()).isNull());
    assertThat(serialized()).doesNotContain("PRIVATE_");
  }

  private MockMvc mvc(WebApplicationContext application) {
    return MockMvcBuilders.webAppContextSetup(application)
        .addFilter(new ApiErrorObservation.ObservationFilter(), "/api/*")
        .build();
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableWebMvc
  static class MvcConfiguration {
    @Bean
    TestController controller() {
      return new TestController();
    }

    @Bean
    TestAdvice advice() {
      return new TestAdvice();
    }
  }

  @RestController
  @TestComponent
  static class TestController {
    @GetMapping("/api/v1/test/conflict")
    void conflict() {
      throw new BusinessConflict();
    }

    @GetMapping("/api/v1/test/{id}/storage")
    String storage(@PathVariable String id) {
      throw new StorageFailure("PRIVATE_DATABASE");
    }

    @GetMapping("/api/v1/test/status/{code}")
    ResponseEntity<Void> status(@PathVariable int code) {
      return ResponseEntity.status(code).build();
    }
  }

  @RestControllerAdvice
  @TestComponent
  static class TestAdvice {
    @ExceptionHandler(BusinessConflict.class)
    ResponseEntity<Void> conflict() {
      return ResponseEntity.status(409).build();
    }

    @ExceptionHandler(StorageFailure.class)
    void storage(HttpServletRequest request, HttpServletResponse response) throws IOException {
      new ApiProblems(new ObjectMapper())
          .write(request, response, 503, "TEST_STORAGE_UNAVAILABLE", "Unavailable");
    }
  }

  static final class StorageFailure extends RuntimeException {
    StorageFailure(String message) {
      super(message);
    }
  }

  static final class BusinessConflict extends RuntimeException {}
}
