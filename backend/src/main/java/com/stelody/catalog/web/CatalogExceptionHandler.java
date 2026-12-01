package com.stelody.catalog.web;

import com.stelody.auth.web.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(
    basePackages = {
      "com.stelody.song.controller",
      "com.stelody.member.controller",
      "com.stelody.milestone"
    })
public class CatalogExceptionHandler {
  private final ApiProblems problems;

  public CatalogExceptionHandler(ApiProblems problems) {
    this.problems = problems;
  }

  @ExceptionHandler(CatalogException.class)
  void catalog(CatalogException exception, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    problems.write(
        request,
        response,
        exception.status(),
        exception.code(),
        exception.getMessage(),
        exception.fieldErrors());
  }

  @ExceptionHandler({
    MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  void invalid(Exception error, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    var invalid =
        error instanceof MethodArgumentTypeMismatchException mismatch
                && mismatch
                    .getParameter()
                    .getContainingClass()
                    .equals(com.stelody.milestone.SongMilestoneController.class)
            ? new CatalogException(400, "INVALID_MILESTONE_QUERY", "마일스톤 조회 조건을 확인해 주세요")
            : CatalogException.invalid();
    problems.writeInvalid(request, response, invalid.code(), invalid.getMessage(), error);
  }
}
