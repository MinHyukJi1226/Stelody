package com.stelody.member.controller;

import com.stelody.catalog.web.ParticipantFilters;
import com.stelody.member.dto.MemberDtos;
import com.stelody.member.service.MemberService;
import com.stelody.song.dto.SongDtos;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MemberController {
  private final MemberService members;

  public MemberController(MemberService members) {
    this.members = members;
  }

  @GetMapping("/api/v1/members")
  @Operation(
      summary = "멤버 목록",
      description =
          "활동 중 멤버를 먼저, 졸업 멤버를 마지막에 표시합니다. 각 상태 내에서 기수·지정 표시 순서 오름차순(미지정은 데뷔일·이름·ID 순)입니다. 기수·표시 순서·데뷔일 미등록은 해당 그룹의 마지막입니다. 다음 페이지에는 nextCursor를 그대로 전달하며, 이전 이름순 커서는 400 INVALID_CATALOG_QUERY이므로 첫 페이지부터 다시 조회합니다.")
  public MemberDtos.Page list(
      @RequestParam(defaultValue = "ALL") String status,
      @RequestParam(defaultValue = "20") int size,
      @RequestParam(required = false) String cursor) {
    return members.list(status, size, cursor);
  }

  @GetMapping("/api/v1/members/{id}")
  @Operation(summary = "멤버 상세")
  public MemberDtos.Detail detail(@PathVariable UUID id) {
    return members.detail(id);
  }

  @GetMapping("/api/v1/members/by-slug/{slug}")
  @Operation(
      summary = "영문 주소로 멤버 상세 조회",
      description =
          "멤버 slug는 소문자 영문으로 시작하며 소문자 영문·숫자·하이픈 1~40자입니다. 일치하지 않으면 404입니다. 반환된 member.id로 곡 목록을 조회합니다.")
  public MemberDtos.Detail detailBySlug(@PathVariable String slug) {
    return members.detailBySlug(slug);
  }

  @GetMapping("/api/v1/members/{id}/songs")
  @Operation(
      summary = "멤버의 공개 곡 목록",
      description =
          "participation=ALL(전체)·SOLO(확정 참여자 1명)·MULTIPLE(2명 이상)을 지원합니다. 멤버와 외부 아티스트의 확정 참여자를 합산하며 미확정 참여자는 제외합니다. type·정렬·totalCount·커서에 동일한 조건을 적용합니다. 참여 조건을 바꾸면 커서를 버리고 첫 페이지부터 조회합니다.")
  public SongDtos.Page songs(
      @PathVariable UUID id,
      @RequestParam(required = false) String type,
      @Parameter(
              schema =
                  @io.swagger.v3.oas.annotations.media.Schema(
                      allowableValues = {"ALL", "SOLO", "MULTIPLE"}))
          @RequestParam(required = false)
          String participation,
      @RequestParam(required = false) Boolean multipleParticipants,
      @Parameter(deprecated = true) @RequestParam(required = false) Boolean collaboration,
      @Parameter(
              description =
                  "3D는 공개 3D 영상이 연결된 곡만, STANDARD는 대표 영상이 일반 버전인 곡만, 생략하면 전체입니다. 조건 변경 시 첫 페이지부터 조회합니다.")
          @RequestParam(required = false)
          String videoVersion,
      @RequestParam(required = false) String sort,
      @RequestParam(defaultValue = "20") int size,
      @RequestParam(required = false) String cursor) {
    String participants =
        ParticipantFilters.resolve(participation, multipleParticipants, collaboration);
    Boolean threeD =
        switch (videoVersion) {
          case null -> null;
          case "3D" -> true;
          case "STANDARD" -> false;
          default -> throw com.stelody.catalog.web.CatalogException.invalid();
        };
    return members.songs(id, type, participants, sort, size, cursor, threeD);
  }
}
