package com.stelody.milestone;

import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class SongMilestoneController {
  private final SongMilestoneService service;

  public SongMilestoneController(SongMilestoneService service) {
    this.service = service;
  }

  @GetMapping("/api/v1/songs/{id}/milestones")
  @Operation(
      summary = "곡의 영상별 달성 이력",
      description =
          "익명 읽기 전용입니다. 공개 곡의 영상에 대해 최근 36개월(UTC 달력 기준) 이내 실제 감지한 달성 목표를 target 내림차순으로 제공합니다. youtubeId를 생략하면 기존과 같이 현재 대표 영상입니다. youtubeId를 지정하면 해당 곡에 연결된 공개 영상의 이력만 반환합니다. 3D 등 다른 영상의 이력을 합치거나 대신 반환하지 않습니다. size 기본 20·범위 1~100이며 nextCursor로 추가 조회합니다. 목표는 10만 회 간격이고 detectedAt은 실제 달성 시각이 아닌 서버 확인 시각입니다. 첫 관측 이전·기존 삭제 이력은 복원하지 않으며 조회수 감소에도 과거의 실제 감지 기록은 유지합니다. 같은 영상·목표는 보관 중 중복되지 않습니다. 메인 달성 소식의 24시간·최신 10곡 정책은 유지합니다. 기록 없음은 200 items=[]·hasNext=false·nextCursor=null이며 저장소 장애를 빈 결과로 처리하지 않습니다. 잘못된 size·커서·다른 곡 커서·11자 YouTube ID 형식 오류는 400 INVALID_MILESTONE_QUERY입니다. 대표 영상 또는 youtubeId 선택 변경 후 기존 커서는 409 MILESTONE_VIDEO_CHANGED로 처음부터 재조회합니다. 다른 곡의 영상·비공개·미등록 영상은 404 CATALOG_NOT_FOUND입니다. 명시적으로 지정한 공개 영상의 이력은 대표 영상이 변경돼도 계속 조회할 수 있습니다. 비공개·숨김·미등록 등 일반 공개 카탈로그 조건에 맞지 않는 곡은 404 CATALOG_NOT_FOUND입니다. 조회로 외부 API 호출이나 수집을 실행하지 않으며 계정 로그인·YouTube 소유자 권한을 요구하지 않습니다.")
  public ResponseEntity<MilestoneDtos.History> history(
      @PathVariable UUID id,
      @RequestParam(defaultValue = "20") int size,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false) String youtubeId) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(service.history(id, size, cursor, youtubeId));
  }
}
