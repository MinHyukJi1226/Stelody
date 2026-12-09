package com.stelody.monitoring;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;

/** Observe after existing advice/security has decided the status; never resolve exceptions here. */
@Configuration(proxyBeanMethods = false)
public class ApiErrorObservation {
  static final String ERROR = ApiErrorObservation.class.getName() + ".error";
  static final String SENT = ApiErrorObservation.class.getName() + ".sent";
  static final String ROUTE = ApiErrorObservation.class.getName() + ".route";

  public static void remember(HttpServletRequest request, Throwable error) {
    request.setAttribute(ERROR, error);
  }

  @Bean
  ObservationResolver backendExceptionObservation() {
    return new ObservationResolver();
  }

  @Bean
  FilterRegistrationBean<ObservationFilter> backendErrorObservationFilter() {
    var registration = new FilterRegistrationBean<>(new ObservationFilter());
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
    registration.setAsyncSupported(true);
    registration.setDispatcherTypes(
        DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
    registration.addUrlPatterns("/api/*");
    return registration;
  }

  static final class ObservationResolver implements HandlerExceptionResolver, Ordered {
    @Override
    public int getOrder() {
      return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public ModelAndView resolveException(
        HttpServletRequest request, HttpServletResponse response, Object handler, Exception error) {
      remember(request, error);
      return null;
    }
  }

  static final class ObservationFilter extends OncePerRequestFilter {
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
      return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
      return false;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      Throwable escaped = null;
      try {
        chain.doFilter(request, response);
      } catch (ServletException | IOException | RuntimeException error) {
        escaped = error;
        throw error;
      } finally {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null) request.setAttribute(ROUTE, pattern.toString());
        if (!request.isAsyncStarted() && request.getAttribute(SENT) == null) {
          var error = escaped != null ? escaped : (Throwable) request.getAttribute(ERROR);
          if (error == null)
            error = (Throwable) request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
          int status = escaped == null ? response.getStatus() : 500;
          if (status >= 500) {
            request.setAttribute(SENT, Boolean.TRUE);
            BackendErrors.captureApi(
                error,
                request.getMethod(),
                (String) request.getAttribute(ROUTE),
                status,
                response.getHeader("X-Trace-Id"));
          }
        }
      }
    }
  }
}
