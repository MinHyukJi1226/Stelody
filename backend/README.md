# Stelody 백엔드

> 마이그레이션은 구 V1~V35를 통합한 `V1__initial_schema.sql` 하나로 시작합니다.
> 기존 운영/개발 DB는 초기 SQL을 재실행하지 않고 명시적인 이력 전환을 먼저 완료해야 합니다.
> 이후 변경은 V2부터 추가합니다. 이 문서의 V19~V35 언급은 통합 전 구조/변경 이력 기준입니다.
> [전환·원복·구버전 백업 호환 절차](tools/README.md)를 따라 검증하며, 앱 기동 시 자동 전환하지 않습니다.

스텔라이브 노래 정보의 검색·개인 목록·수집 API를 제공하는 Spring Boot 서버입니다.

## 로컬 실행

운영과 분리된 로컬 프론트·개발 DB 구성은 [개발 환경 안내](../infra/development/README.md)를 따릅니다. `sh backend/tools/run-development.sh`로 전용 PostgreSQL(15432)과 백엔드(8080)를 실행할 수 있습니다.

Java 21과 실행 중인 Docker가 필요합니다. 저장소 루트에서 실행합니다.

```sh
docker compose -f infra/compose.yml up -d
cd backend
./gradlew bootRun --args='--spring.profiles.active=local'
```

- 서버: <http://localhost:8080>
- 상태 확인: <http://localhost:8080/actuator/health>
- Swagger: <http://localhost:8080/swagger-ui.html>
- Google 로그인은 OAuth 클라이언트 환경변수와 `local,google` 프로필을 추가해야 합니다. [아래 로그인 설정](#상세-설정)를 참고하세요.

## 검증

`backend/`에서 실행합니다.

```sh
./gradlew test                 # 단위 테스트
./gradlew check bootJar        # 포맷·단위·DB 통합 테스트·실행 jar
```

전체 검증에는 Docker가 필요합니다. 통합 테스트는 별도 PostgreSQL에서 실행합니다.

## 운영

| 항목 | 주소·방식 |
| --- | --- |
| API 문서 | [Swagger](https://stelody-backend.onrender.com/swagger-ui.html) · [OpenAPI JSON](https://stelody-backend.onrender.com/v3/api-docs) |
| 서버·DB | Render · Supabase PostgreSQL |
| 조회수 갱신 | Spring 예약 실행, 한국 시간 매시간 정각 |
| 신규 영상 탐색 | 한국 시간 매일 00:00, 조회수 갱신 후 실행 |
| 신규 영상 알림 | 활성화 시 YouTube Hub 알림 수신 후 해당 영상만 확인·후보 저장 |
| DB 백업 | GitHub Actions에서 매시간 47분 확인, 유효한 백업이 없거나 24시간이 지나면 생성 |

신규 영상 탐색은 검토 후보를 수집합니다. 신규 커버 자동 공개·급상승·기념일 후보 기능은 정책 확인 전까지 비활성으로 유지합니다. YouTube 연결은 Google OAuth 테스트 사용자 범위에서 사용합니다.

서버 중지·절전이나 작업 지연으로 실제 실행은 늦어질 수 있습니다. Render 내부 수집의 실패 이메일은 현재 연결하지 않았으며 관리자 수집 상태와 서버 로그에서 확인합니다.

### 백엔드 Sentry 오류 추적

기본은 비활성화입니다. 프론트와 구분되는 **백엔드용 Sentry 프로젝트**의 DSN을 서버에 설정한 뒤 활성화합니다. SDK는 오류 전송만 사용하며 빌드에서 소스 업로드나 Sentry 인증 토큰을 요구하지 않습니다.

| 환경 변수 | 기본값·용도 |
| --- | --- |
| `SENTRY_ENABLED` | `false`. `true`일 때만 SDK 초기화·외부 전송 |
| `SENTRY_DSN` | 빈 값. 활성화 시 필수인 백엔드 프로젝트 DSN |
| `SENTRY_ENVIRONMENT` | 일반·로컬 `development`, `prod`·`render` 프로필 `production` |
| `SENTRY_RELEASE` | `RENDER_GIT_COMMIT`이 있으면 해당 커밋, 없으면 생략. CLI 수집은 실행 커밋을 직접 지정 가능 |

Render에서는 위 DSN과 `SENTRY_ENABLED=true`를 설정하고 배포합니다. 개발에서 확인할 때는 개발용 DSN과 `SENTRY_ENVIRONMENT=development`를 명시합니다. 테스트 프로필은 항상 비활성화하며, 일반 빌드·테스트에는 DSN이 필요 없습니다. 활성화했는데 DSN이 비어 있으면 시작을 거부합니다. 비활성화하려면 `SENTRY_ENABLED=false`로 변경 후 재배포합니다.

- API는 기존 예외 처리와 보안 처리가 끝난 뒤 **5xx만** 관찰합니다. 400·401·403·404·409·429, 정상 리다이렉트는 전송하지 않습니다. 기존 응답·CSRF·권한·트랜잭션 처리는 유지합니다.
- 자체 처리되어 외부로 던져지지 않는 수집·탐색·재시도·최초공개 갱신·영상 정보 갱신·검토 정보 복구·마일스톤 추가 수집·Hub 구독·플레이리스트 내보내기의 실패 경계에도 명시적으로 연결합니다. API 오류는 요청당 한 번만 전송하며 비동기 응답은 최종 디스패치에서 판정합니다.
- 수집의 할당량 소진·시간 예산 소진·작업 잠금 경쟁·영상 준비 전·허용되지 않거나 없는 채널·YouTube 404, 내보내기의 재연결 필요·외부 목록 변경·영상 이용 불가·결과 확인 대기·할당량 소진은 예상된 처리 결과로 제외합니다. 이 결과들은 기존 DB 상태·서버 로그로 확인합니다.
- 전송 항목은 예외 **종류·코드 위치·원인 체인(최대 8개, 각 80프레임)**, 작업 구분, 배포 버전, 환경입니다. 수집·내보내기의 고정 오류 코드도 포함합니다. API는 HTTP 상태·서버에 선언된 라우트 패턴과 서버가 발급한 `traceId`도 포함합니다. 실제 경로의 사용자 ID·콜백 토큰을 대신 넣지 않습니다.
- 예외 메시지·SQL·공급자 응답·헤더·쿠키·요청 본문·쿼리·사용자 정보·IP·임의 로그/문맥·소스 코드·첨부 파일은 전송하지 않습니다. SDK 문맥이 추가되어도 전송 직전 허용 항목으로 다시 구성하며, 이 경계를 거치지 않는 SDK 이벤트는 폐기합니다. 메시지를 제거하므로 세부 공급자 오류 문구는 Sentry에서 확인할 수 없습니다.
- 로그 수집·성능 추적·프로파일링·자동 세션 수집은 끕니다. 오류는 메모리 큐 최대 30개에서 비동기로 전송하고 디스크에 보관하지 않습니다. Sentry 전송 실패는 API 응답이나 수집·내보내기 결과를 바꾸지 않으며, 큐 초과·프로세스 종료 때 일부 이벤트는 유실될 수 있습니다.

Sentry는 Render의 서버 중단·헬스체크와 GitHub Actions 백업 실패 알림을 대체하지 않습니다. 프로세스가 오류를 전송하기 전에 종료되거나 별도 Python 백업 도구에서 난 오류는 기존 모니터링에서 확인합니다. 운영 활성화 전 Sentry 프로젝트의 데이터 저장 리전·보관 기간을 확인하고 개인정보 처리 관련 서비스 목록에 반영합니다.

## 상세 설정

필요한 항목만 펼쳐서 확인하세요. API 요청·응답은 Swagger를 기준으로 합니다.

<details>
<summary>Google 로그인 · API 연동</summary>

- Google Cloud의 **Web application** OAuth 클라이언트에 로컬 `/api/v1/auth/callback/google` URI를 등록하고 사용할 계정을 Test users에 추가합니다.
- `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`을 실행 환경에 주입하고 `local,google` 프로필로 실행합니다. Spring Boot는 `.env`를 자동으로 읽지 않습니다. [.env.example](../.env.example)은 형식 참고용입니다.
- Swagger에서 인증하려면 같은 브라우저로 `/api/v1/auth/google?returnTo=%2Fswagger-ui.html`에 이동해 로그인한 뒤 GET `/api/v1/auth/csrf`의 token을 **Authorize → csrf**에 입력합니다.
- 개인 API는 SESSION 쿠키, 관리자 API는 ADMIN 역할이 필요합니다. 변경 요청에는 CSRF 응답의 `headerName`·`token`을 전달하고 로그인·재인증·로그아웃 뒤에는 새 토큰을 받습니다.
- 플레이리스트·관리 설정 변경은 현재 `version`을 전달합니다. 409이면 최신 내용을 다시 조회합니다. 다른 회원의 목록은 404이며 오류는 Problem JSON의 `code`·`status`·`traceId`로 처리합니다.
- 즐겨찾기는 최근 저장순(`savedAt` 내림차순, 동률이면 `songId` 내림차순)만 지원합니다. 중복 저장은 순서를 유지하고 해제 후 재저장은 맨 앞으로 이동합니다. 이용 불가 항목도 순서를 유지하며 다음 페이지에 기존 `nextCursor`를 그대로 전달합니다. 페이지 크기는 변경할 수 있고, 조회 중 새 저장 항목은 첫 페이지를 새로 조회합니다.
- GET `/api/v1/me/playlists?songId=<UUID>`는 각 목록의 `containsSong`으로 곡 저장 여부를 반환합니다. 이용 불가 곡도 이미 저장되어 있으면 `true`, 미저장·존재하지 않는 UUID는 `false`입니다. `songId` 생략 및 생성·상세·변경 응답은 `null`입니다. 목록 정렬·커서·개수는 그대로이며, 추가 요청의 `version`·중복 검증은 계속 사용합니다.
- 전체 순서 편집은 GET `/api/v1/me/playlists/{id}/items`의 모든 페이지를 같은 `version`으로 모은 뒤 PUT `/api/v1/me/playlists/{id}/order`에 그 버전과 원하는 순서의 전체 `itemIds`를 전달합니다. `songId`가 아닌 항목 `id`이며 이용 불가 항목도 포함합니다. 누락·중복은 400, 조회·저장 중 `409 PLAYLIST_CHANGED`이면 첫 페이지부터 다시 읽고 편집 내용을 확인합니다. 성공 시 새 버전을 사용합니다.
- 로컬 프론트 → 운영 API 연결은 `GOOGLE_LOCAL_REDIRECT_URI=http://localhost:5173/api/v1/auth/callback/google`로 활성화합니다. Google Web 클라이언트에도 같은 승인된 리디렉션 URI를 등록합니다. 미설정 시 비활성이고 서버는 localhost·127.0.0.1 콜백만 허용합니다.
  - 로그인 시작: `/api/v1/auth/google?loginClient=local&returnTo=%2Flogin`. `loginClient` 생략 시 기존 운영 로그인입니다. 임의 값·중복·비활성 연결은 400 `INVALID_LOGIN_CLIENT`입니다. `returnTo`의 내부 경로 제한은 유지합니다.
  - 프론트: API 기본 주소 `/api/v1`, 개발 프록시 대상 `https://stelody-backend.onrender.com`. `/api` 전체(시작·authorize·callback·세션·CSRF·로그아웃)를 같은 프록시로 전달합니다. 쿠키의 Secure·HttpOnly·SameSite·Path는 개발 프록시에서도 유지합니다. 브라우저의 localhost 지원을 사용하고, 쿠키가 차단되는 환경에서는 로컬 HTTPS를 사용합니다. 운영 서버의 Secure 쿠키와 CORS 설정은 변경하지 않습니다.
  - 복귀: 성공·실패·취소 후 선택된 로컬 origin의 `returnTo`로 이동합니다. 생략 시 성공은 로컬 `/api/v1/me`, 실패는 기존 401 JSON입니다. 선택은 OAuth state와 함께 5분간 저장하며 Host/Forwarded 헤더·콜백 쿼리로 변경할 수 없습니다. 실제 로그인은 `/me`로 확인합니다.
  - 지원 범위: `loginClient`는 일반 Google 로그인만 선택합니다. YouTube 연결은 아래 별도 `callbackClient`를 사용하며 탈퇴 재인증은 기존 운영 콜백을 사용합니다. Google 콘솔 등록·운영 환경변수·프론트 프록시 설정 후 실제 계정으로 검증합니다.
- 로그인 `returnTo`는 `/`로 시작하는 내부 UI 경로만 허용합니다. 최대 2,048자이며 외부 주소·경로 우회·`/api`·`/actuator`는 거절합니다. 같은 브라우저에서 5분 안에 완료해야 합니다. 생략하면 `/api/v1/me`로 이동합니다. `loginResult`는 안내용이며 실제 로그인은 `/api/v1/me`로 확인합니다.
- 세션은 비활동 30분·생성 후 최대 12시간입니다. **일반 USER는 최초 Google 로그인부터 30일간 자동 로그인**합니다. 별도 `STELODY_LOGIN` 쿠키(Secure·HttpOnly·SameSite=Lax·Path=/)를 검증해 다음 API 요청에서 새 세션을 만들며, 복구·탈퇴 재인증은 30일 기한을 연장하지 않습니다. 관리자에게는 발급하지 않습니다. 로그아웃은 현재 기기의 자격과 복구 세션을 폐기하며 다른 기기는 유지합니다. 계정 삭제·상태·역할 변경은 모든 자격을 폐기합니다.
- 프론트는 기존 세션·CSRF API를 사용하고 모든 `Set-Cookie`를 프록시에서 그대로 전달합니다. 짧은 세션 복구에는 기존 유효 CSRF 헤더를 사용할 수 있지만, 로그인·명시적 재인증·로그아웃 뒤에는 다시 조회합니다. 503 `LOGIN_STORAGE_UNAVAILABLE`은 확인·복구·폐기 실패이며 로그인 해제나 변경 성공으로 처리하지 않습니다. 30일 만료·쿠키 삭제 후에는 Google 로그인이 필요합니다.
- V25는 로그인 유지 자격 테이블과 계정 변경 시 폐기 트리거를 추가합니다. `SPRING_FLYWAY_ENABLED=false`인 운영에는 **새 코드 배포 전에 전용 마이그레이터로 V25를 적용**합니다. 런타임 역할만 자격 테이블에 접근하며 복구 시 자격은 제외됩니다.
- **탈퇴 결과 확인:** 최종 DELETE 전에 POST `/api/v1/me/withdrawal-requests`(로그인·CSRF, 본문 없음)로 `{id, queryToken, expiresAt}`을 발급받아 같은 탭 `sessionStorage`에 저장합니다. 발급 후 24시간이며 연장하지 않습니다. DELETE `/api/v1/me`에 선택 `Withdrawal-Request-Id: id`를 전달하면 한 번만 접수하며 로그인·CSRF·재인증 조건은 그대로입니다. 헤더 생략 시 기존 DELETE 계약을 유지하지만 사후 조회는 제공하지 않습니다.
  - GET `/api/v1/withdrawal-requests/{id}` + `X-Withdrawal-Token`은 세션·계정 삭제 후에도 해당 요청만 읽습니다. 토큰은 조회 전용이며 URL·로그에 넣지 않습니다. 서버에는 해시만 저장하고 개인정보를 응답하지 않습니다.
  - `COMPLETED`: 계정 삭제와 같은 트랜잭션으로 확정. `PROCESSING`: 접수·처리 중. `NOT_COMPLETED`: 확정된 업무 거절(`code`). `UNKNOWN`: 미접수(`WITHDRAWAL_NOT_SUBMITTED`)·커밋 불확실·처리 중단 등 확인 불가. 처리 시작 후 2분을 넘긴 PROCESSING도 UNKNOWN으로 안내하며 후속 완료가 확인되면 바뀔 수 있습니다.
  - PROCESSING만 `pollAfterSeconds=3`·`Retry-After: 3`에 맞춰 재조회합니다. 새로고침은 저장한 같은 ID·토큰을 사용합니다. 완료·확정 미완료·만료 시 저장값을 삭제합니다. 응답 유실·UNKNOWN에는 자동 DELETE나 새 ID 반복 접수를 하지 않습니다. 미접수는 요청이 아직 전송 중일 수 있어 확정 미완료로 처리하지 않습니다.
  - 400 `INVALID_WITHDRAWAL_REQUEST_ID`·`INVALID_WITHDRAWAL_TOKEN`, 404 `WITHDRAWAL_RESULT_NOT_FOUND`(기록 없음·잘못된 권한), 410 `WITHDRAWAL_RESULT_EXPIRED`, 503 `WITHDRAWAL_RESULT_STORAGE_UNAVAILABLE`을 구분하고 완료로 처리하지 않습니다. DELETE 409 `WITHDRAWAL_REQUEST_UNAVAILABLE`은 없거나 다른 계정·만료·이미 사용한 ID입니다. 결과 기록은 만료 후 정리하고 백업·복구에서 제외합니다. V26 결과 테이블이 필요하므로 자동 마이그레이션이 꺼진 운영에는 **새 코드 배포 전에 V26을 적용**합니다. 추가 환경변수는 없습니다.
- 탈퇴는 POST `/api/v1/me/reauthentications`로 같은 계정을 재인증한 뒤 새 CSRF로 5분 내 DELETE `/api/v1/me`를 호출합니다. 철회·탈퇴 기록 저장 실패 시 계정은 유지됩니다.
  - 선택 JSON `{"returnTo":"/확정된-탈퇴-화면","callbackClient":"local"}`을 보내고 응답 `authorizationUrl`로 브라우저를 이동합니다. `returnTo`는 최대 2,048자 내부 UI 경로만, `callbackClient`는 `default`(기본)·`local`만 허용합니다. 본문·필드·null 생략을 지원합니다. `returnTo` 생략 + default는 기존 콜백·확인 JSON 복귀를 유지하고, local에서 경로를 생략하거나 신뢰할 복귀 정보가 사라지면 `/api/v1/me/withdrawal-confirmation`으로 돌아갑니다.
  - 새 프론트 복귀용 기본 콜백: `GOOGLE_REAUTHENTICATION_REDIRECT_URI=<같은 세션을 쓰는 공개 origin>/api/v1/auth/callback/google-reauthentication`. 프론트·API가 프록시로 연결되면 콜백도 같은 공개 `/api` 프록시를 사용합니다. `GOOGLE_REAUTHENTICATION_FRONTEND_ORIGIN=https://<프론트 도메인>`으로 복귀 origin을 지정할 수 있고 미설정 시 상대 경로로 복귀합니다. 도메인·연결 방식은 배포 준비 때 함께 확정합니다.
  - 로컬 콜백: `GOOGLE_REAUTHENTICATION_LOCAL_REDIRECT_URI=http://localhost:5173/api/v1/auth/callback/google-reauthentication-local`. Google Web OAuth 클라이언트 승인 URI에 새 기본·로컬 콜백을 모두 등록합니다. 기존 Google 로그인·YouTube 연결 설정과 별개이며 운영 값은 배포 준비 때 설정합니다. 시작·콜백·확인·CSRF·최종 탈퇴는 같은 `/api` 프록시 세션을 사용하고 모든 `Set-Cookie` 및 Secure·HttpOnly·SameSite를 유지합니다.
  - 새 흐름은 303으로 `reauthResult=success/cancelled/failed`, 취소·실패 시 허용 `reauthError`를 전달합니다. 원문 코드·토큰·state·오류는 URL에 넣지 않습니다. 잘못된 state·세션 만료로 저장 경로를 신뢰할 수 없으면 등록된 origin의 기본 확인 API로 복귀합니다. 오류 코드는 OpenAPI 콜백 설명을 참고합니다.
  - 복귀 값은 안내용입니다. GET `/api/v1/me/withdrawal-confirmation`의 실제 상태·만료를 확인하고 CSRF를 다시 조회한 뒤, 사용자가 최종 버튼을 누를 때만 DELETE합니다. 재인증·5분 유효기간은 30일 로그인 유지 기한을 연장하지 않습니다. 세션이 만료된 OAuth 요청을 자동 로그인으로 되살리지 않습니다.
  - 탈퇴 409: `REAUTHENTICATION_REQUIRED`(재인증 없음·만료·세션 변경), `YOUTUBE_EXPORT_BUSY`(작업 중), `YOUTUBE_REVOCATION_PENDING`(연결 철회 대기). 503: `ACCOUNT_STORAGE_UNAVAILABLE`·`WITHDRAWAL_JOURNAL_UNAVAILABLE`·`LOGIN_STORAGE_UNAVAILABLE`. 완료로 표시하거나 자동 탈퇴 재요청하지 않습니다. 401·403은 기존 로그인·CSRF 계약입니다.
  - 복귀 정보는 기존 세션 OAuth 요청에 저장하므로 DB 마이그레이션은 없습니다.
- 조회수는 대표 영상 하나의 실제 관측값이며 미관측 날짜는 null입니다. 커버는 공식 커버 영상, 오리지널은 공식 MV 또는 MV가 없을 때 공식 음원을 대표로 사용합니다. 영상 간 조회수를 합산하지 않습니다.
- 공개 곡 검색 `q`는 공백·영어 대소문자를 구분하지 않습니다. 곡·원곡 제목과 별칭, 참여 멤버·아티스트 이름과 별칭에 같은 규칙을 적용하며 표시 제목은 검색 정규화와 별개입니다. `q`는 기존처럼 원문 최대 200자이고 빈 검색어는 빈 결과입니다.
- 메인 **YouTube 공개 예정**은 GET `/api/v1/songs/upcoming`의 `items`를 사용합니다. 수집이 활성화된 멤버·그룹 채널의 공개 예약 영상에 대해 `youtubeId`, YouTube 원본 `title`, `channelName`, UTC `scheduledStartAt`, 원본 `url`, `thumbnailUrl`을 반환합니다. 썸네일은 수집 시 확인한 YouTube 원본 URL을 사용하며 확인된 이미지가 없으면 `null`입니다. 화면에서 한국 시간으로 표시하고 YouTube 출처와 링크를 함께 제공합니다. 시작 시각이 가까운 순으로 최대 50건이며, 시작 시각 경과·수집 비활성 채널은 제외합니다. 마지막 확인 기록이 오래돼도 미래 예약은 유지하며 비공개·삭제 등 취소가 확인되면 제거합니다. 일반 예약 방송과 최초공개 유형을 추정하지 않습니다.
- 업로드 알림과 신규 탐색으로 예약을 기록하고, 정각 수집 성공 시 재확인이 필요한 일정 최대 50건을 한 묶음으로 갱신합니다. 시간과 썸네일 변경은 실제 관측값을 반영하며 비공개·취소·공개 시작이 확인되면 목록에서 제거합니다. 화면 조회는 YouTube를 호출하지 않습니다. V31 적용 후 배포하며 일정 캐시는 백업에서 제외합니다. 기존 예약은 다음 관측부터 썸네일을 채우고, 복원 후에는 업로드 알림·신규 탐색으로 일정을 다시 채웁니다.
- 메인 조회수 소식은 GET `/api/v1/songs/milestones`의 `approaching`·`achievements`를 사용합니다. 10만 회부터 10만 회 간격이고 각 목표까지 **5천 회 이하**로 남으면 임박입니다. 임박은 남은 횟수·곡 ID 순, 달성은 확인 후 24시간 이내 곡별 최신 1건씩 최대 10곡입니다. 같은 시각에 여러 목표를 넘기면 가장 높은 목표를 표시합니다. `detectedAt`은 실제 달성 시각이 아닌 관측 시각이며 최초 관측은 기준점만 만듭니다. 조회수 감소·재시작·같은 관측 재처리로 동일 목표를 중복 생성하지 않습니다. 숨김·이용 불가·대표 영상 교체·2시간 초과 관측은 제외합니다. `DISABLED/PENDING/READY`로 비활성·관측 없음·조회 가능을 구분하며 빈 배열은 정상 결과입니다. 목록·추천·관련 곡 카드와 조회수 정렬·커서는 정각 공개 집계 기준을 유지합니다. 공개 곡 카드의 현재 조회수 `viewCount`·확인 시각 `viewsObservedAt`은 유지합니다. 임박 소식의 `approaching.target`·`approaching.viewCount`·`approaching.observedAt`은 기존대로 유지해 남은 조회수를 계산할 수 있습니다. 달성 소식의 `achievements.target`은 유지합니다.
- 공개 조회수 추이 API `GET /api/v1/songs/{id}/views`는 제거되어 404를 반환합니다. `GET /api/v1/songs/trending`은 기존 선정·정렬을 유지하면서 `status`, `publicationId`, `referenceAt`, `items: [{song}]`만 반환하며 순위·조회수·증가량 수치는 제공하지 않습니다. 프론트는 급상승 증가량·숫자 순위와 추이 API 사용만 중단하며 현재 조회수는 계속 표시할 수 있습니다. 내부 수집·달성 판정·조회수 정렬은 유지하고 기존 DB 기록은 삭제하지 않습니다.
- 추가 조회는 등록된 곡의 공개 대표 영상 중 임박 영상만 대상으로 합니다. 최근 1~6시간 이력의 실제 증가 속도로 도달 시간을 계산하고 15분 이내 예상은 1분, 6시간 이내는 10분, 나머지·감소·이력 부족은 60분 간격입니다. 한 번 정체하면 10분, 연속 두 번 이상 정체하면 60분으로 늘립니다. 분당 최대 50개를 한 묶음으로 조회하고 정각 수집·업로드 알림과 같은 잠금을 사용합니다. 정각 첫 1분은 기존 수집에 양보합니다. 통신 오류는 15분, 쿼터 초과는 60분 동안 추가 조회를 멈춥니다. 예상 시각은 내부 스케줄에만 사용하며 즉시 감지를 보장하지 않습니다. 정각 공개 집계·조회수 정렬·커서는 바꾸지 않고 프론트 GET으로 외부 API를 호출하지 않습니다.
- `VIEW_MILESTONES_ENABLED` 기본값은 false이며 수집기·예약 수집도 활성화돼야 추가 확인합니다. 운영 적용은 V29를 먼저 적용한 후 배포·활성화합니다. V29는 수집 역할의 카탈로그 읽기·전용 상태 쓰기 권한과 런타임 읽기 권한을 추가하며 계정·세션 접근은 허용하지 않습니다. 메인 소식은 24시간만 노출하고 달성 이력은 36개월, 관측 상태는 30일간 보관하며 정각 수집에서도 만료 데이터를 정리합니다. 백업에서는 기존 조회수 이력처럼 새 상태·소식·대기 제어 데이터를 제외합니다. 복원 후에는 새 기준점부터 시작하며 이전 소식을 재발행하지 않습니다. V19~V28 백업 호환은 유지합니다.
- GET `/api/v1/songs/{id}`의 `relatedSongs`는 같은 `work.id`의 다른 `COVER` 중 현재 곡에 없는 확정 멤버가 한 명 이상 참여한 곡만 반환합니다. 일반 공개 목록과 같은 노출·대표 영상 조건을 적용하고 곡 ID 중복 없이 조건 적용 후 `publishedAt`·곡 ID 내림차순 최대 6개입니다. 원곡 정보·일치하는 커버가 없으면 `[]`이며 페이지 조회는 지원하지 않습니다.
- 곡별 검색 별칭은 관리자 `GET /api/v1/admin/songs/{id}`의 `aliases`에서 조회합니다. 신규 등록 POST·기존 수정 PUT에 전체 별칭 배열(최대 50개, 각 300자)을 보냅니다. 삭제할 별칭을 빼고 저장하며 `[]`는 모두 삭제합니다. `version`·변경 사유를 함께 전달하고 `title`은 따로 관리합니다.
- 원곡 수정은 기존 PUT `/api/v1/admin/works/{id}`를 사용합니다. 링크·노래방 입력값이 같으면 배열 순서와 관계없이 행 ID·`checkedAt`(미확인 `null` 포함)을 보존하므로 아티스트 정정으로 확인 시각이 갱신되지 않습니다. 실제 추가·변경된 자료만 새로 저장하고 배열에서 빠진 자료는 삭제합니다. 전체 입력·`version`·변경 사유와 기존 관리자 권한·CSRF·감사 계약을 유지합니다.
- 곡 검색·멤버별 곡 목록의 `totalCount`는 검색어·필터·공개 조건에 일치하는 전체 고유 곡 수입니다. 페이지 크기·정렬·커서와 무관하며 빈 검색·결과 없음은 `0`입니다. `items.length`는 현재 페이지 크기이고 무한 스크롤은 기존 `nextCursor`·`hasNext`를 사용합니다. 요청 사이 카탈로그가 바뀌면 전체 개수도 달라질 수 있습니다.
- GET `/api/v1/songs/years`는 일반 탐색과 같은 공개 조건을 만족하는 곡의 검색 가능 연도(1900~2100)를 `{"years": [2026, 2025]}`로 제공합니다. 대표 영상 공개일의 한국 시간 기준이며 중복 없이 내림차순, 곡이 없으면 빈 배열입니다. 현재 검색어·유형·멤버 필터와 무관한 전체 선택지로 사용합니다.
- 멤버 목록은 활동 중 → 졸업 순이며, 각 상태 안에서 기수·지정 표시 순서 오름차순(미지정은 데뷔일·이름·ID 순)입니다. 기수·표시 순서·데뷔일 미등록은 해당 그룹 마지막입니다. 이전 이름순 커서는 400 `INVALID_CATALOG_QUERY`이므로 첫 페이지부터 다시 조회합니다.
- 공개 멤버 목록·상세와 관리자 멤버 등록·수정·상세의 `unitName`은 기수와 별도인 유닛명, `chzzkUrl`·`xUrl`은 HTTPS 링크입니다. 미등록이면 `null`, YouTube 채널이 없으면 `channels: []`입니다. 관리자 PUT에서 새 필드를 생략하거나 null·빈 문자열로 보내면 기존 값을 지우므로 유지할 값은 함께 전달합니다.
- V20에는 운영자가 제공한 기존 11명 프로필 초기값이 포함됩니다. 카탈로그의 멤버 ID가 일치할 때만 적용하며 멤버를 새로 생성하지 않습니다. 이후 변경은 관리자 API를 사용합니다.
- V21은 ABYSS 4명과 수집용 공식 채널을 등록하고 기존 11명의 데뷔일·생일을 보완합니다. 새 멤버 프로필 이미지는 null이며, 동일 이름·채널이 이미 등록돼 있으면 중복 생성 대신 마이그레이션이 실패하므로 먼저 등록 상태를 확인합니다.
- GET `/api/v1/admin/songs`는 기존 `id/name/version/status`에 `participants`, `discoveredAt`, `missingFields`, `informationComplete`를 제공합니다. 참여자는 멤버·외부 아티스트 순서이며 미확정 항목도 `confirmed=false`로 표시합니다. 발견일은 연결된 영상 후보의 최초 발견 시각이고 기록이 없으면 `null`입니다. 자동 등록 목록의 누락 코드 6개에 `members/representativeVideo`를 더하며, 선택 별칭(`aliases`)만 없으면 완성입니다. 공개 설정(`status`)과 완성도는 독립적이며 전체 곡에 같은 기준을 적용합니다.
- GET `/api/v1/admin/inbox`는 신규 검토(`PENDING+REVIEW`), 자동 등록 곡의 정보 보완, 기념일 `PENDING` 후보, 최근 24시간 미해결 수집 실패 작업 수를 반환합니다. 보완 완료·검토 처리·해당 원본 작업 재시도 성공 시 집계에서 제외합니다. 기념일 후보는 만료·비활성 근거도 재검토 대상으로 포함합니다. 실패 목록은 `/api/v1/admin/collection-failures`에 응답의 `failureWindowStart/checkedAt`을 `from/to`로 전달하면 같은 기간으로 조회합니다. 집계 단위·누락 조건은 OpenAPI에 명시하며 기존 설정·수집 현황 API를 함께 사용합니다.
- 아티스트 등록 응답 유실 복구: 프론트가 POST 전에 UUID와 원래 본문(`version: 0`, `name`, `aliases`, `reason`)을 보관하고 `POST /api/v1/admin/artists`의 선택 `Idempotency-Key` 헤더로 UUID를 보냅니다. 최초 성공은 기존 응답 형태로 201, 같은 ID·본문 재전송은 동일 아티스트 ID의 현재 정보와 중복 후보를 200으로 반환하며 `Idempotency-Replayed: true`입니다. 같은 ID·다른 본문은 409 `ARTIST_REGISTRATION_REQUEST_CONFLICT`, 처리 중 재전송은 409 `ARTIST_REGISTRATION_PROCESSING`입니다. 헤더 생략은 기존 등록 방식이며 결과 복구·중복 방지를 제공하지 않습니다.
- GET `/api/v1/admin/artist-registrations/{requestId}`는 등록한 관리자 본인만 로그인 후 조회합니다. `NOT_PROCESSED/PROCESSING/COMPLETED/FAILED`와 완료 시 `artistId`, 실패 시 `errorCode`를 반환하며 처리 중 재조회 간격은 3초입니다. 인증·CSRF·본문 검증 등 접수 전 거절은 본인 기록이 없을 수 있고, 조회 장애·401·403·503을 미처리로 취급하면 안 됩니다. 실패한 요청은 같은 ID로 다시 실행하지 않습니다. 새로고침 후에도 보관한 ID·본문으로 확인·재전송하며 새 ID로 반복 접수하지 않습니다.
- 결과 조회 기간은 최초 접수 후 24시간이며 연장되지 않습니다. 만료 조회·재전송은 410 `ARTIST_REGISTRATION_RESULT_EXPIRED`; 만료 결과 상세는 정리하고 중복 방지용 UUID·본문 해시·소유자·접수/만료 시각은 유지합니다. 2분 지난 비활성 처리 중 요청은 1분 간격 정리에서 `FAILED/ARTIST_REGISTRATION_INTERRUPTED`가 되며 실행 중 잠긴 요청은 보존합니다. 아티스트·감사·완료 기록은 같은 트랜잭션입니다. V28은 요청 기록과 최소 런타임 권한을 추가하므로 운영 자동 마이그레이션이 꺼져 있으면 배포 전에 적용합니다. 백업에는 중복 방지 기록을 보존하고 복원 시 만료 결과를 정리·중단된 진행 상태를 실패로 전환합니다.
- 후보 목록 GET `/api/v1/admin/reviews`는 `status=PENDING`이 기본이며 `ALL`은 전체 검토 상태를 조회합니다. 전체 조회에도 `disposition`(만료 출처는 DEFERRED)·페이지 조건·정렬을 동일하게 적용합니다. 목록·상세의 `registeredSongId`는 `registeredVideoId` 영상에 현재 연결된 곡 ID(UUID 또는 null)이며 미등록 후보는 null입니다.
- 신규 검토는 후보 선택 → 등록·삭제 예정 수 확인 → 실행 순서로 처리하며 곡별 입력 단계는 없습니다. GET `/api/v1/admin/reviews/completion`의 `items`(ID·버전, 최대 10000건)와 `requestId`, `selected`(1~100건)를 POST 같은 경로로 보내면 선택 곡 생성·대표 영상 연결·미선택 후보/종속 이력 삭제를 한 트랜잭션으로 처리합니다. 하나라도 실패하면 모두 취소하고, 확인 후 들어온 새 후보·등록 곡·보류/제외 후보·수집 지점은 유지합니다. 선택 없는 삭제는 허용하지 않고 수집 직후 자동 삭제도 하지 않습니다.
- 등록 요청은 `requestId`, 최초 검토 대상 전체의 `items: [{id,version}]`, `selected: [{id}]`(1~100건)만 전달합니다. 곡별 `SongInput`·`kind`·사유 입력은 없습니다. 서버가 수집 제안과 현재 분류 규칙으로 COVER/ORIGINAL을 결정하고 후보 영상을 대표 영상으로 연결합니다. 재판정 후에도 유형 미확정이면 기본 COVER 초안으로 등록하고 추후 수정합니다. 이 기본값은 선택 등록에만 적용하며 수집 분류·자동 공개 정책은 유지합니다. 분류 충돌·빈/초과 길이 제목은 `409 CANDIDATE_CLASSIFICATION_REQUIRED` 및 `selected[i].id`의 사유 코드로 전체 취소합니다.
- 제목은 NFKC·공백 정리 후 확인된 솔로 커버 크레딧만 제거하고 나머지는 영상 제목 초안을 유지합니다. 기존 솔로 크레딧과 채널 연결이 일치할 때만 멤버를 확정하며 단체·듀엣·외부 참여 등은 빈 참여자 배열로 남깁니다. COVER 영상은 OFFICIAL_COVER, ORIGINAL은 명시된 MV/음원 표식에 따라 OFFICIAL_MV/AUDIO, 불명확하면 OTHER입니다. 후보에 자동 공개에 필요한 방송 메타데이터가 없으므로 **DRAFT**로 등록하고 기존 자동 공개 설정은 유지합니다. 확정하지 못한 원곡·별칭·곡별 링크·노래방·기념/협업 정보는 비워 둡니다. 기존 관리자 곡 목록·상세의 `missingFields`로 보완하고 수정 API로 공개합니다. 솔로 자동 등록 전용 목록에는 추가하지 않습니다.
- 선택한 커버의 원곡은 등록 시 설명란(`snippet.description`)의 명시적 원곡 크레딧·YouTube 링크 → 원곡자·링크 크레딧과 일치하는 기존 원곡 제목·별칭 → YouTube 제목 검색 순서로 보완합니다. 검색은 첫 페이지 최대 5건에서 곡명과 아티스트/채널 일치 또는 배급사 자동 생성 Topic 크레딧을 확인하며, 다른 커버·동명곡·서로 다른 원곡 후보는 자동 확정하지 않습니다. 일반 Original 표기의 곡명을 가수로 사용하지 않고 믹싱·일러스트 등 제작 크레딧도 제외합니다. 기존 원곡은 같은 원곡 영상 ID 또는 일치하는 원곡자 크레딧으로 재사용하며 제목·별칭만으로 합치지 않습니다. 원곡자를 모르는 새 원곡 영상은 별도 미완성 원곡으로 저장합니다. 일반 Original 텍스트는 필수 가수 검색 조건으로 쓰지 않고 명시적 원곡자만 가수 조건에 적용합니다. 기존 아티스트는 재사용하고 빈 아티스트·YouTube 링크만 보완하며 기존 제목·별칭·크레딧·링크·노래방은 보존합니다. 근거 URL은 `sourceUrl` 또는 감사 기록에 남기고 설명란 원문은 저장하지 않습니다.
- 원곡 외부 조회는 기존 `YOUTUBE_API_KEY`를 사용하며 묶음 전체 최대 20초, 동일 제목 검색은 첫 페이지 1회입니다. 설명란은 50개 단위, 묶음 안의 동일 영상·검색은 재사용합니다. API 키 없음·쿼터 초과·통신/시간 초과·미확정 정보는 곡 등록을 막지 않으며 없는 항목은 빈칸으로 남깁니다. 한도·통신 실패 후 묶음의 추가 외부 조회는 중단합니다. ORIGINAL 곡에는 원곡 조회를 하지 않고 정기 수집·자동 공개 범위도 유지합니다. 원곡 생성·보완·감사와 후보 등록·삭제는 한 트랜잭션이며 동일 요청 재전송 시 외부 조회·원곡 변경을 반복하지 않습니다. 추가 DB 마이그레이션은 없습니다.
- 변경 충돌은 `409 REVIEW_VERSION_CONFLICT`로 전체 취소합니다. 응답 유실 시 요청 ID·본문 전체를 그대로 재전송합니다. 재전송은 `replayed=true`와 기존 `registeredSongs`, `deletedCount=0`(추가 삭제 없음)을 반환하고 정보 재구성·감사 기록도 반복하지 않습니다. `hasMore=true`면 다음 묶음을 별도로 검토합니다. ADMIN·CSRF가 필요하며 서버 고정 사유와 요청별 `BATCH_REGISTER` 감사를 기록합니다. V27을 그대로 사용하며 추가 마이그레이션·권한 변경은 없습니다.
- 입력 오류는 기존 최상위 `code`와 함께 `fieldErrors: [{field, code, message}]`를 반환합니다. `links[0].url`·`aliases[1]`처럼 객체 속성은 점, 배열 위치는 0부터 시작하는 인덱스로 구분합니다. 오류 코드는 `REQUIRED/INVALID_FORMAT/INVALID_SIZE/OUT_OF_RANGE/DUPLICATE/INVALID_VALUE`이며 메시지는 고정 안내 문구입니다. 잘못된 JSON 구조·인증·필드와 무관한 업무 오류는 빈 배열이고, 입력값·비밀번호·토큰은 반환하지 않습니다.
- V24는 YouTube OAuth 상태에 복귀 경로·콜백 선택·콜백 URI를 추가합니다. 운영에서 `SPRING_FLYWAY_ENABLED=false`라면 새 버전 배포 전에 전용 마이그레이터로 적용합니다. 기존 동의 요청은 기본 콜백·복귀 경로로 이어갈 수 있습니다.
- YouTube 계정 연결: CSRF를 포함해 POST `/api/v1/me/youtube/authorizations`에 선택 JSON `{"returnTo":"/library/youtube","callbackClient":"local"}`을 보내고 응답 `authorizationUrl`로 이동합니다. 본문·필드를 생략하면 `/library/youtube`·`default`입니다. 내부 경로만 허용하며 경로·클라이언트는 세션/state에 묶어 5분간 한 번 사용합니다.
  - 로컬: `YOUTUBE_LOCAL_REDIRECT_URI=http://localhost:5173/api/v1/me/youtube/callback/local`을 서버에 설정하고 Google Web OAuth 클라이언트에도 같은 URI를 추가합니다. `/api` 프록시를 통해 기존 로그인 세션·CSRF를 그대로 사용하며 쿠키 속성은 제거하지 않습니다. Google 로그인용 `GOOGLE_LOCAL_REDIRECT_URI`와 별도 설정입니다.
  - 운영: 일반 콜백은 기존 `YOUTUBE_EXPORT_REDIRECT_URI`를 유지합니다. 프론트·API가 같은 origin이면 복귀는 상대 경로이고, 별도 origin이면 서버의 `YOUTUBE_FRONTEND_ORIGIN=https://<프론트 도메인>`에 경로 없는 HTTPS origin을 지정합니다. 요청에서 외부 복귀 URL을 받지 않습니다.
  - 복귀: 303으로 `youtubeResult=success/cancelled/failed`, 취소·실패 때만 `youtubeError`를 전달합니다. 기본 화면은 `/library/youtube`이며 세션 만료·잘못된 state도 각 클라이언트의 기본 화면으로 돌아옵니다. 성공 URL만으로 연결을 확정하지 말고 GET `/api/v1/me/youtube/connection`을 다시 조회합니다. 401이면 로그인 후 다시 연결합니다. 코드·토큰·state·내부 오류는 프론트 URL로 전달하지 않습니다. 오류 코드 전체는 OpenAPI 콜백의 303 응답을 참고합니다.
- YouTube는 같은 Google 계정의 추가 동의를 받습니다. 내보내기에는 UUID `requestId`와 목록 `version`이 필요하며 요청 당시 이름·순서를 새 비공개 목록으로 복사합니다. 이용 불가 곡은 제외합니다. `UNCERTAIN`은 기존 작업을 확인·재시도하고 새 작업으로 반복하지 않습니다. 취소·연결 해제·탈퇴는 외부 목록을 삭제하지 않습니다.

활성 내보내기 복구는 `GET /api/v1/me/youtube-exports/active`를 사용합니다. 본인의 `QUEUED·RUNNING·FAILED·UNCERTAIN` 작업을 기존 `Job` 전체와 같은 `200 {job: {...}}`로 반환하며, 대상이 없으면 `200 {job: null}`입니다. `job` 필드는 항상 존재합니다. `playlistId`·`version`은 접수 당시 원본 목록·버전이며 다른 탭·기기에서도 같은 작업을 조회합니다. `SUCCEEDED·CANCELLED`는 제외하고 조회 자체는 작업을 생성·재시도·취소하거나 YouTube를 호출하지 않습니다. 기능 비활성화·연결 재동의 필요 상태에서도 조회할 수 있습니다. 미인증·세션 만료는 기존 개인 API의 401, 저장소 조회 실패는 503 `EXPORT_LOOKUP_UNAVAILABLE`입니다. 조회 실패를 작업 없음으로 처리하지 않습니다. `EXPORT_ALREADY_ACTIVE`·접수 응답 유실 시 먼저 조회하고 `job.playlistId`의 화면에서 기존 작업을 확인합니다. GET에는 CSRF 토큰이 필요하지 않으며 `Cache-Control: no-store`를 유지합니다.

| 설정 | 기본값·조건 |
| --- | --- |
| 개인 목록 한도 | `FAVORITE_LIMIT=5000`, `PLAYLIST_LIMIT=50`, `PLAYLIST_ITEM_LIMIT=500` |
| 내보내기 | `YOUTUBE_EXPORT_ENABLED`, `YOUTUBE_EXPORT_REDIRECT_URI`, `YOUTUBE_TOKEN_ENCRYPTION_KEY` |
| 자동 커버 공개 | `COVER_AUTO_PUBLICATION_POLICY_ALLOWED`와 관리자 활성화 모두 필요 |
| 급상승 | `TRENDING_ENABLED`와 `TRENDING_POLICY_ALLOWED` 모두 필요 |
| 기념일 후보 | `SPECIAL_EVENT_REVIEW_ENABLED`와 `SPECIAL_EVENT_POLICY_ALLOWED` 모두 필요 |

내보내기는 Data API v3·`youtube.force-ssl` 추가 동의·승인된 콜백과 base64로 인코딩한 별도 32바이트 암호화 키가 필요합니다. 철회가 끝나기 전에 키를 제거하지 않습니다. 공개 사용자 제공과 파생 데이터 기능은 Google 심사·정책 확인을 별도로 진행합니다.

Swagger GET 조회는 `local`·`prod`에서 활성화됩니다. `SPRINGDOC_API_DOCS_ENABLED=false`로 명세·UI를 모두 닫거나 `SPRINGDOC_SWAGGER_UI_ENABLED=false`로 UI만 닫습니다. Swagger 변경 요청도 실제 데이터를 변경합니다.

OpenAPI 파일은 Docker 실행 상태에서 `backend/`의 아래 명령으로 생성합니다.

```sh
./gradlew integrationTest --tests com.stelody.OpenApiIntegrationTest --no-daemon
```

성공 시 `backend/build/openapi/stelody-openapi.json`이 생성됩니다. 전체 check에도 포함되며 CI의 `backend-openapi-<커밋 SHA>` 아티팩트와 해당 커밋을 기준으로 연동합니다.

</details>

<details>
<summary>프론트 연동용 상태값 · 오류 코드</summary>

곡 검색 `GET /api/v1/songs`는 선택 날짜 `startDate`·`endDate`(`YYYY-MM-DD`, 1900~2100)를 지원합니다. 대표 영상 공개일의 한국 날짜 기준으로 양 끝을 포함하며 한쪽만 지정할 수 있습니다. `year`와 함께 지정할 수 없습니다. 기간은 `totalCount`·커서에도 적용하며 기간을 바꾸면 커서를 버립니다. 잘못된 날짜는 400 `INVALID_CATALOG_QUERY`와 `fieldErrors`로 반환합니다(`INVALID_DATE`·`DATE_OUT_OF_RANGE`·`INVALID_DATE_RANGE`·`CONFLICTING_FILTER`).


응답 필드의 가능한 값과 의미는 OpenAPI enum·description에 명시합니다. 여러 명의 참여 여부는 `multipleParticipants`이며 콜라보 표시와 구분합니다. 검색 확인 상태와 사이트 공개 상태도 별도입니다.

### 참여 인원과 기념·협업 표시

- 곡 카드의 `multipleParticipants`는 확정된 멤버·외부 참여자가 2명 이상인지 나타냅니다. 멤버 집계의 `songCounts.multipleParticipants`도 같은 공개 조건으로 계산합니다.
- 곡 검색과 멤버별 곡 목록의 `multipleParticipants=true`는 여러 명이 참여한 곡만 조회합니다. 기본 false는 인원 제한 없음입니다. 이전 검색 파라미터 `collaboration`도 호환용으로 같은 조건으로 해석합니다. 둘을 함께 보내면 값이 같아야 하며, 다르면 400 `INVALID_CATALOG_QUERY`와 양쪽 `fieldErrors`의 `CONFLICTING_FILTER`를 반환합니다.
- 멤버 집계의 이전 이름 `songCounts.collaborations`는 기존 클라이언트 호환을 위해 같은 숫자를 함께 반환하고 OpenAPI에서 deprecated로 표시합니다. 새 연동에는 `multipleParticipants`를 사용합니다. 곡 카드의 `collaboration` 필드는 제거하여 잘못된 콜라보 배지의 근거로 제공하지 않습니다.
- `multipleParticipants`로 ‘콜라보’ 배지를 만들지 않습니다. 게임·IP·브랜드 협업의 표시는 관리자가 확인한 `isSpecialEvent`·`specialEventLabel`을 사용합니다. 생일·데뷔·주년·신의상 등도 같은 특별 목적 필드에 포함되므로 `isSpecialEvent=true`만으로 게임 콜라보를 판정하지 않습니다. 자유 입력 문구를 그대로 표시하며 고정 분류나 문구 기반 자동 추론을 추가하지 않습니다.
- 특별 목적 문구는 해당 스텔라이브 곡에만 귀속됩니다. 같은 원곡을 공유하는 다른 커버로 전파하지 않습니다. 기존 커서의 참여 인원 조건은 유지되며 필터를 변경하면 커서를 버리고 첫 페이지부터 조회합니다.

| 필드 | 값·의미 |
| --- | --- |
| 곡 `type` | `ORIGINAL` 오리지널, `COVER` 커버 |
| 멤버 `activityStatus` | `ACTIVE` 활동 중, `GRADUATED` 졸업; 외부 참여자는 null |
| 곡 `visibility`·관리자 곡 `status` | `DRAFT` 초안, `PUBLISHED` 공개 설정, `HIDDEN` 숨김; 실제 공개 API 조건은 별도로 적용 |
| 검색 `visibility`·`searchVisibility` | `UNCHECKED` 미확인, `NORMAL` 정상 검색, `DIFFICULT` 검색 어려움 |
| YouTube 연결 `status` | `DISABLED` 기능 비활성·연결 없음, `DISCONNECTED` 미연결, `CONNECTED` 연결됨, `RECONNECT_REQUIRED` 추가 동의 필요, `REVOKING` 철회 중 |

내보내기 상태별 동작은 다음과 같습니다. retry 접수 성공은 작업 완료를 의미하지 않으며, 작업 상태를 다시 조회합니다.

| 내보내기 `status` | 의미 | retry | cancel |
| --- | --- | --- | --- |
| `QUEUED` | 대기 | 현재 상태 유지 | `CANCELLED` |
| `RUNNING` | 처리 중 | 현재 상태 유지 | `CANCELLED` |
| `SUCCEEDED` | 완료; 건너뛴 곡 포함 가능 | 현재 상태 유지 | 현재 상태 유지 |
| `FAILED` | 실패 | 연결 확인 후 `QUEUED` | `CANCELLED` |
| `UNCERTAIN` | 외부 쓰기 결과 불확실 | 연결 확인 후 `QUEUED`, 원격 결과 대조 후 재개 | `CANCELLED` |
| `CANCELLED` | 취소 | 409 `EXPORT_NOT_RETRYABLE` | 현재 상태 유지 |

retry는 기능 활성화가 필요합니다. `UNCERTAIN`에서는 새 요청으로 반복하지 않고 같은 작업을 확인·재시도합니다. 확인되지 않으면 다시 `UNCERTAIN`에 머무를 수 있습니다. 취소해도 진행 중인 외부 요청은 반영될 수 있고 이미 만든 YouTube 목록·곡은 삭제하지 않습니다. `totalCount = copiedCount + skippedCount + remainingCount`이며 불확실 상태의 남은 수는 미반영 수로 단정하지 않습니다.

`Job.errorCode=YOUTUBE_TOKEN_UNAVAILABLE`은 토큰 갱신 중 외부 오류입니다. 기존 연결·작업을 유지하므로 잠시 후 같은 작업의 retry를 호출합니다. 새 내보내기를 접수하지 않습니다. `invalid_grant`로 연결이 `RECONNECT_REQUIRED`가 되면 추가 동의가 필요합니다.

HTTP 오류는 `ApiProblem.code`로 구분합니다. `fieldErrors[].code`는 입력칸 오류, `Job.errorCode`는 비동기 작업 사유입니다. OpenAPI의 오류 응답에 `x-error-codes`와 처리 의미를 제공합니다. 다음은 주요 안내 코드이며, 새 코드는 일반 오류 안내와 `traceId`로 처리합니다.

| HTTP·코드 | 프론트 처리 |
| --- | --- |
| 401 `AUTHENTICATION_REQUIRED`·`SESSION_EXPIRED` | 다시 로그인 |
| 403 `ACCESS_DENIED` | 권한·새 CSRF 확인 |
| 400 `INVALID_CATALOG_QUERY`·`INVALID_FAVORITE_QUERY`·`INVALID_PLAYLIST_REQUEST`·`INVALID_CATALOG_REQUEST`·`INVALID_EXPORT_REQUEST` | 입력·커서 확인; `fieldErrors`가 있으면 입력칸에 표시 |
| 409 `PLAYLIST_SONG_ALREADY_EXISTS` | 이미 담긴 곡 표시; 즐겨찾기 중복 저장은 204 성공 |
| 409 `FAVORITE_LIMIT_REACHED`·`PLAYLIST_LIMIT_REACHED`·`PLAYLIST_ITEM_LIMIT_REACHED` | 저장·생성 한도 안내 |
| 409 `PLAYLIST_CHANGED`·`CATALOG_VERSION_CONFLICT` | 최신 자료를 읽고 편집 내용 확인 |
| 409 `CATALOG_DATA_CONFLICT` | 중복·연결 조건 확인 |
| 409 `VIEW_PUBLICATION_CHANGED` | 조회수순 목록의 이전 커서를 버리고 첫 페이지부터 조회 |
| 409 `YOUTUBE_CONNECTION_REQUIRED`·`YOUTUBE_REVOCATION_PENDING` | 추가 동의 또는 철회 완료 대기 |
| 409 `EXPORT_REQUEST_REUSED`·`EXPORT_ALREADY_ACTIVE`·`NO_EXPORTABLE_SONGS` | 요청 ID 재사용 조건·기존 작업·공개 곡 확인 |
| 404 `CATALOG_NOT_FOUND`·`PLAYLIST_NOT_FOUND`·`EXPORT_NOT_FOUND` | 접근 가능한 자료 없음 안내; 내보내기는 연결 해제·보관 기한 경과로도 삭제 가능 |
| 503 `YOUTUBE_EXPORT_DISABLED`·`YOUTUBE_OAUTH_UNAVAILABLE` | 기능 비활성·설정 준비 중 안내 |

</details>


<details>
<summary>DB · Render 배포 · 관리자 지정</summary>

PostgreSQL 17을 사용합니다. Supabase는 프로젝트 Connect 화면의 **Session pooler 전체 호스트·5432**와 `sslmode=verify-full`을 사용합니다. 세션 잠금이 필요한 수집·내보내기·마이그레이션에는 Transaction pooler를 사용하지 않습니다.

신규 빈 DB는 [Supabase 역할 SQL](../infra/deploy/prepare-supabase-roles.sql), 직접 운영하는 DB는 [일반 역할 SQL](../infra/deploy/prepare-roles.sql)로 준비합니다. 기존 역할·스키마를 덮어쓰지 않습니다. 비밀번호는 대화형 psql의 `\password`로 따로 설정합니다.

| 역할 | 용도 |
| --- | --- |
| `stelody_migrator` | app/session 스키마 소유·Flyway |
| `stelody_app` | 웹·세션 |
| `stelody_collector` | 수집 전용; 회원·개인 목록·세션·OAuth 접근 없음 |
| `stelody_operator` | 관리자 지정 전용 |

Supabase 접속 이름에는 프로젝트 접미사가 붙지만 `DB_RUNTIME_ROLE`은 실제 역할명입니다. 웹 `DB_URL/USERNAME/PASSWORD`와 `DB_MIGRATION_USERNAME/PASSWORD`를 분리합니다. 마이그레이션 후 웹에서 해당 비밀번호를 제거하면 `SPRING_FLYWAY_ENABLED=false`를 적용하고 다음 스키마 변경 전에 다시 마이그레이션합니다.

수집·운영 기능 사용 전 스키마 소유자로 [infra/sql](../infra/sql/)의 collector·discovery·statistics-collector·collection-operations·collection-rule·cover-publication·admin-operator 권한 SQL을 적용합니다. 실제 역할명을 확인하고 `official-channels.sql`의 채널·멤버 관계도 검토합니다. 신규 DB의 카탈로그는 별도로 등록하며 로컬 후보 ID·회원·세션을 운영에 그대로 복사하지 않습니다.

| Render 항목 | 값 |
| --- | --- |
| Source / Branch / Language | Stelody GitHub / `main` / Docker |
| Region / 프로필 / 포트 | Singapore / `prod,google,render` / `10000` |
| Root Directory / Build Context | 빈칸 / 저장소 루트 `.` |
| Dockerfile / Health Check | `backend/Dockerfile.render` / `/actuator/health` |

[Backend CI](../.github/workflows/backend-ci.yml)가 테스트를 통과한 같은 실행의 JAR로 `linux/amd64` 운영 이미지를 만들고 `ghcr.io/minhyukji1226/stelody-backend:<전체 커밋 SHA>`에 게시합니다. Render는 `RENDER_GIT_COMMIT`에 해당하는 이미지를 가져와 실행하므로 Gradle·Maven 다운로드와 소스 빌드를 수행하지 않습니다. PR에서는 이미지 생성·가져오기·실행 구성을 검증하며 게시하지 않습니다.

Render Auto-Deploy는 **After CI Checks Pass**로 설정합니다. main의 이미지 게시까지 성공해야 CI가 통과합니다. GHCR 패키지는 첫 게시 시 비공개이므로 최초 1회 실행 이미지의 공개 설정을 확인한 뒤 배포합니다. 이미지는 검증된 JAR·시작 스크립트만 포함하고 실제 운영 설정은 Render Environment에서 주입합니다. `latest` 대신 커밋 태그를 사용하고, 롤백에 필요한 이전 이미지도 보관합니다. CI의 Maven 다운로드나 GHCR 게시·가져오기 실패는 여전히 CI 또는 배포 실패로 표시됩니다.

로컬에서는 `./backend/gradlew -p backend bootJar` 후 아래 명령으로 운영 이미지를 검증할 수 있습니다. Render용 Dockerfile을 직접 빌드할 때는 `RENDER_GIT_COMMIT`이 필요합니다.

```sh
docker build --platform linux/amd64 -f backend/Dockerfile.release -t stelody-render:local .
docker build --platform linux/amd64 -f backend/Dockerfile.render \
  --build-arg STELODY_IMAGE_REPOSITORY=stelody-render \
  --build-arg RENDER_GIT_COMMIT=local -t stelody-render-pull:local .
```

런타임 이미지는 Ubuntu 패키지 저장소 대신 공식 `age` v1.2.1 정적 배포본을 사용합니다. amd64·arm64별 SHA-256을 Dockerfile에 고정해 검증하고 `/usr/bin/age`와 `/usr/bin/age-keygen`에 설치합니다. 다운로드 또는 무결성 검사 실패 시 빌드를 중단합니다.

[render.env.example](../infra/deploy/render.env.example)을 참고해 실제 값을 Render Environment에 넣습니다. `DB_CA_CERTIFICATE_BASE64`는 공개 CA이며 시작 스크립트가 `/tmp/stelody-db-ca.crt`로 준비합니다. 웹·수집 JDBC URL의 `sslrootcert`도 같은 경로여야 합니다. 예시로 기존 운영 설정을 통째로 덮어쓰지 않습니다.

Google에는 실제 HTTPS 주소의 `/api/v1/auth/callback/google`, `/api/v1/me/youtube/callback`을 등록합니다. 명시한 `GOOGLE_REDIRECT_URI`, `YOUTUBE_EXPORT_REDIRECT_URI`와 일치해야 합니다. render 기본값은 `RENDER_EXTERNAL_URL`을 사용합니다.

CI 성공 후 main을 배포하도록 Auto-Deploy를 설정하고 **Live 상태·커밋**을 확인합니다. 롤백 전에는 이전 앱과 새 스키마의 호환성을 확인합니다. 배포 후 health·공개 API·인증/CSRF·시험 계정의 개인 기능·수집·백업 결과를 확인합니다.

관리자 지정은 별도 `ADMIN_DB_URL/USERNAME/PASSWORD`와 기존 ACTIVE 회원 UUID를 사용합니다. 저장소 루트에서:

```sh
java -jar backend/build/libs/stelody-0.0.1-SNAPSHOT.jar --admin-account \
  --user-id=<회원 UUID> --role=ADMIN --reason='운영 담당자 확인'
```

`--role=USER`로 철회합니다. 웹·수집 자격 증명을 대신 쓰지 않습니다. Linux 직접 배포 설정은 [infra/deploy](../infra/deploy/)에 있으며 비공개 설정 파일을 컨테이너 UID 10001이 읽도록 준비하고 웹 포트를 HTTPS 프록시에 연결합니다.

</details>

<details>
<summary>정기 수집 설정 · 수동 실행</summary>

| 환경변수 | 설정 |
| --- | --- |
| `COLLECTOR_ENABLED` / `COLLECTOR_SCHEDULED_ENABLED` | 둘 다 true |
| `COLLECTOR_DB_URL/USERNAME/PASSWORD` | 수집 전용 계정·TLS URL |
| `YOUTUBE_API_KEY` / `DISCOVERY_ENABLED` | 수집 키 / 신규 탐색 활성화 |
| `COLLECTION_RETRY_ENABLED` | 관리자 재시도 활성화 |
| `DISCOVERY_CLASSIFICATION_ALLOWED` | 제목 분류 허용; 자동 공개와 별도 |
| `SELF_KEEP_ALIVE_ENABLED` | render에서 공개 health 주소에 5분 간격 자체 요청 |

웹 프로필에 collector를 추가하지 않습니다. 기동 1분 후 현재 시간 슬롯·당일 탐색을 보충하고 미완료·실패 작업은 15분 뒤 다시 확인합니다. 완료되면 추가 확인을 예약하지 않습니다. 관리자 재시도는 다음 정각 또는 보충 실행에서 처리하며 과거 조회수는 만들어 채우지 않습니다.

정기 수집은 Render의 Spring에서 실행합니다. GitHub Actions의 수집 workflow는 제거했으며 수동 수집·과거 탐색은 아래 로컬 실행 명령을 사용합니다.

**YouTube 업로드 알림:** `COLLECTOR_ENABLED=true`·`DISCOVERY_ENABLED=true`인 웹 서버에 아래 설정을 추가하면 공식 Hub의 업로드·제목/설명 변경 알림으로 해당 영상을 확인합니다. 기존 채널 목록의 수집 활성 `GROUP/MEMBER`만 구독하며 기존 분류·중복 검사와 자동 공개 설정/정책 게이트를 재사용합니다. 이 기능은 자동 공개 설정을 켜지 않습니다. 매일 00시 탐색과 매시간 조회수 갱신을 유지하고, 기존 프론트 API·화면 재조회 방식을 사용합니다.

| 환경변수 | 값 |
| --- | --- |
| `DISCOVERY_PUSH_ENABLED` | 기본 `false`, 운영 활성화 시 `true` |
| `DISCOVERY_PUSH_CALLBACK_ORIGIN` | 외부에서 접근 가능한 HTTPS 백엔드 origin. 생략 시 `RENDER_EXTERNAL_URL`. 경로·쿼리·사용자 정보 없이 지정 |
| `DISCOVERY_PUSH_SECRET` | 비공개 랜덤 문자열 32~128 UTF-8 바이트. 예: `openssl rand -hex 32`로 생성하여 서버 환경에만 저장 |

기동 1분 후 전용 스케줄러에서 구독을 요청하고 5분마다 대상·갱신 필요 여부를 확인합니다. 요청 lease는 24시간이며 Hub가 확인한 실제 lease의 만료 1시간 전부터 갱신합니다. 확인을 기다리는 요청은 5분 후 재시도하고, Hub 접수 응답만으로 구독 완료를 판단하지 않습니다. 구독 상태는 메모리에 두므로 재시작 후 재구독합니다. 단일 웹 인스턴스 기준이며 수평 확장 시 구독 확인 상태를 공유하는 보완이 필요합니다. 수집 비활성·외부 채널은 새 구독을 중지하고 콜백을 거절하며 기존 Hub 구독은 lease 만료로 종료됩니다. 새 DB 테이블·마이그레이션·백업 변경은 없습니다.

콜백 `GET/POST /api/v1/integrations/youtube/push/{channel}/{token}`은 Hub 전용이며 프론트 OpenAPI에는 노출하지 않습니다. 채널별 capability와 HMAC 비밀키를 파생해 검증하고 브라우저 세션·CSRF를 사용하지 않습니다. GET은 요청 중인 구독·허용 채널·topic·lease를 확인한 뒤 challenge를 `200 text/plain`으로 반환합니다. POST는 SHA-1/SHA-256 서명, 최대 256KiB·50개 entry의 Atom XML 및 채널 ID를 검증합니다. DTD·외부 엔티티는 금지하며 알림의 제목·링크를 그대로 저장하거나 요청 URL을 따라가지 않습니다.

콜백은 기존 전용 수집 역할·공유 잠금을 사용해 YouTube API에서 최신 정보를 확인하고 저장한 뒤 `204`를 반환합니다. 이미 등록·무시한 영상과 이미 관측한 같은/과거 알림은 반복 저장하지 않습니다. 잘못된 XML은 400, 서명 오류는 403, 비활성/허용되지 않은 채널·구독 확인은 404, 크기 초과는 413입니다. 수집 잠금 충돌·API 지연·쿼터/저장소 실패는 `503 Retry-After: 60`으로 Hub의 제한된 재전송을 유도합니다. 한 알림에 여러 영상이 있으면 먼저 확인된 영상은 저장하고 아직 확인되지 않은 영상은 재전송 때 다시 조회합니다. 외부 조회는 요청당 최대 20초이며 성공을 먼저 응답하고 메모리 작업으로 넘기지 않습니다. Hub 재전송에도 한계가 있으므로 외부 접속 장애·서버 휴면 등에 대한 누락 보완은 매일 탐색이 담당합니다. 즉시 수신 시간을 보장하지 않습니다.

푸시 처리는 업로드 목록의 커서·backfill·일일 탐색 완료 시점을 변경하지 않습니다. 별도 수집 작업 행을 만들지 않아 기존 관리자 작업 집계에는 알림별 실행을 추가하지 않으며, 구독/처리 실패는 비밀값·원문을 제외한 고정 코드 로그로 확인합니다. 원본 XML·구독 비밀키·capability는 DB에 저장하거나 로그로 출력하지 않습니다. 운영 적용은 백엔드 배포 후 위 환경 설정과 실제 Hub 구독 확인이 필요하며 Google 로그인/OAuth 콜백 설정은 변경하지 않습니다.

자체 요청은 실행 중인 서버에서만 동작하며 절전 방지를 보장하지 않습니다. 실제 수집은 로그와 `/api/v1/admin/collection-status`에서 확인합니다. 수집 환경변수와 jar를 준비한 뒤 수동으로 실행할 수 있습니다.

```sh
java -jar backend/build/libs/stelody-0.0.1-SNAPSHOT.jar --collector --discover
```

조회수만 갱신하면 `--discover`를 생략합니다. 과거 탐색은 `--collector --discover --backfill --channel=<채널 UUID> --max-pages=1`을 사용합니다.

</details>

<details>
<summary>암호화 백업 · 독립 탈퇴 기록 · 복구</summary>

백업·복구는 구 V19~V35 및 통합 V1(`schemaGeneration: squashed-v1`)을 구분해 지원하며 멤버 날짜·유닛·링크·표시 순서도 보존합니다. 구 백업의 구조와 이력은 그대로 복원하고, 새 코드 적용 전 [전환 절차](tools/README.md)를 따릅니다. 새 마이그레이션은 백업·복구 검증과 지원 버전 갱신을 함께 완료해야 합니다.

백업은 운영 DB의 검토 후보를 변경하지 않습니다. `pg_dump`의 동일 스냅샷에서 생성되는 SQL/COPY 스트림을 파일에 쓰기 전에 필터링하여 `review_item`의 `source_title`, `source_published_at`, `source_thumbnail_url`, `source_duration_seconds`만 NULL로 저장합니다. 후보 ID·영상 ID·채널·관측 시각·버전·분류·관리자 결정·메모·감사·등록 연결·동일 요청 재전송 이력은 보존합니다. 따라서 검토 후보 원본 캐시는 백업 만료 계산에서 제외하고, 백업에 계속 포함되는 등록 영상과 특별 목적 검토 근거의 원본 기한은 기존대로 검사합니다.

새 백업은 manifest의 `dumpFormat: sql-review-cache-omitted-v1`로 구분하며 SQL 백업 역시 age로 암호화해 업로드합니다. 반드시 최신 복구 도구를 사용합니다. 새 SQL 백업은 오류 시 전체 취소되는 단일 트랜잭션으로 복원하고, 기존 custom-format 백업도 계속 지원합니다. 검토 후보 행 자체와 종속 감사·자동 등록 이력을 제외하지 않으므로 참조와 중복 방지 계약은 유지됩니다.

백업은 카탈로그·회원·즐겨찾기·개인 목록을 보존합니다. 세션·30일 로그인 유지 자격·재인증·탈퇴 결과 조회 권한/기록·YouTube 토큰/동의/내보내기·조회수 표본·수집 작업은 제외합니다. 최대 유효 기간은 7일이며 원본 자료 기한이 먼저 오면 더 짧아집니다. 복구 키와 별도 탈퇴 기록이 필요합니다.

**백업 저장소:** 전용 Private B2 버킷, `stelody/backups/` 범위의 읽기·쓰기·목록·삭제 키를 사용합니다. Object Lock은 끕니다. 업로드 1일 후 숨김·숨김 1일 후 삭제·미완료 대용량 업로드 1일 후 취소를 설정합니다. 일일 처리로 실제 삭제가 늦어질 수 있습니다. 작업은 만료된 모든 버전을 VersionId로 삭제하며 업로드에는 원본 자료 기한이 5일 이상 남아야 합니다. 덤프·암호문 상한은 각각 128MiB입니다.

GitHub environment `production-backup`의 배포 브랜치를 main으로 제한합니다. 무인 실행이 필요하면 매 실행 승인 대기로 멈추지 않도록 보호 설정을 확인합니다.

| 종류 | 이름 |
| --- | --- |
| Secrets 6개 | `BACKUP_DB_HOST`, `BACKUP_DB_USERNAME`, `BACKUP_DB_PASSWORD`, `BACKUP_DB_CA_CERTIFICATE_BASE64`, `BACKUP_B2_ACCESS_KEY_ID`, `BACKUP_B2_SECRET_ACCESS_KEY` |
| Environment Variables | `BACKUP_B2_ENDPOINT`, `BACKUP_B2_BUCKET`, `BACKUP_AGE_RECIPIENT` |
| Repository Variable | `BACKUP_ENABLED=true` |

[백업 workflow](../.github/workflows/database-backup.yml)는 만료 정리 후 최근 백업을 검사합니다. 수동 기본값은 정리만 하며 `backup=true`로 새 백업을 만듭니다. 업로드 후 같은 VersionId의 암호문·checksum·metadata를 다시 읽어 검증합니다. 원본 자료 기한이 5일 미만 남으면 업로드 전에 차단하고 `BACKUP_SOURCE_EXPIRY_TOO_SOON`으로 안내합니다. 저장소·연결의 알 수 없는 오류 원문은 로그에 출력하지 않습니다. 실패 알림은 GitHub Actions 이메일 설정을 사용합니다. 개인키는 GitHub·Render에 주지 않고 서버 밖에도 보관합니다.

**탈퇴 기록:** 백업과 다른 Private 버킷·전용 키를 사용합니다. `stelody/withdrawals/records/`만 8일 후 숨김·숨김 1일 후 삭제를 설정하며 `coverage.json`에는 삭제 규칙을 적용하지 않습니다. 겹치는 규칙을 만들지 않습니다.

Render에 `WITHDRAWAL_JOURNAL_ENABLED=true`, `WITHDRAWAL_B2_ENDPOINT/BUCKET/ACCESS_KEY_ID/SECRET_ACCESS_KEY`, `WITHDRAWAL_AGE_RECIPIENT`, `WITHDRAWAL_LEDGER_ID`를 설정합니다. 키 범위는 `stelody/withdrawals/`이며 버킷 상태·규칙 읽기와 객체 읽기·쓰기가 필요합니다. Docker의 age 경로는 `/usr/bin/age`입니다.

모든 웹 인스턴스가 기록을 켠 릴리스이고 이전 앱·직접 삭제 경로가 중지됐는지 확인한 뒤, 같은 설정을 주입한 비공개 환경에서 **처음 한 번** 시작 기준을 만듭니다.

```sh
python3 infra/backup/withdrawals.py initialize \
  --ledger-id <Render와 같은 UUID> --confirm-all-writers-recording
```

시험 계정 탈퇴를 검증하고 시작 기준 **이후** 새 백업을 만듭니다. 암호화 기록의 저장·다시 읽기에 실패하면 DB 삭제를 취소합니다. 기록 후 DB 확정이 실패해도 기록은 보존하며 복구 삭제 대상에 포함합니다. 기록을 끄거나 직접 삭제해 누락 가능성이 생기면 연속 기록을 확인했다고 선언하지 않습니다.

**복구:** PostgreSQL 17 클라이언트·Python 3.11+·age와 [Python 의존성](../infra/backup/requirements.txt)이 필요합니다. DB 접속은 TLS를 검증하고 비공개 환경·600 권한의 PGPASSFILE로 제공합니다. B2 읽기 키와 `BACKUP_AGE_IDENTITY_FILE`은 복구 환경에만 준비합니다.

1. 웹·수집·내보내기·직접 DB 변경을 모두 멈추고 유효한 백업을 다운로드·복호화합니다.

```sh
python3 infra/backup/offsite.py download --key '<stelody/backups/...age>' --directory /비공개/encrypted
python3 infra/backup/offsite.py unseal --source /비공개/encrypted/<파일>.age --directory /비공개/plain
```

2. 중지 확인 후 30분 안에 탈퇴 기록을 대조합니다. 넘기면 중지 상태를 다시 확인합니다. 연속 기록을 입증할 수 없거나 백업이 시작 기준 이전이면 공개 재개를 진행하지 않습니다.

```sh
python3 infra/backup/withdrawals.py reconcile \
  --backup /비공개/plain/<백업-폴더> \
  --services-stopped-at <실제-중지-확인-시각과-시간대> \
  --confirm-continuous-recording --output /비공개/withdrawals.json
```

3. 원래 역할명·ACL을 준비한 **이름이 다른 빈 DB**에 복원합니다. PGDATABASE도 새 DB로 설정합니다.

```sh
python3 infra/backup/database.py restore \
  --backup /비공개/plain/<백업-폴더> --target stelody_restore \
  --withdrawals /비공개/withdrawals.json
```

4. 탈퇴 대상·개인 자료 잔여 0, 세션·토큰 제외, 카탈로그·개인 목록·권한과 Flyway/JPA를 검증합니다. 재로그인·YouTube 재연결·수집 성공을 확인한 뒤 접속 경로와 정기 실행을 복구합니다.

복구는 조회수 포인터를 초기화하고 자동 공개를 끕니다. `readyForPublicTraffic=false`는 후속 검증 전 상태입니다. 기록의 강제 삭제·상충·불명확한 숨김 등 누락 가능성을 확인해야 하며 대조 도구만으로 연속 기록을 증명하지 않습니다. 스키마 변경 시 백업 제외·정리 SQL과 복구 시험도 갱신합니다.

</details>

실제 비밀번호·API 키·OAuth 토큰·복구 개인키는 Git에 올리지 않습니다. 개발·커밋 규칙은 [AGENTS.md](../AGENTS.md)를 따릅니다.


### 음악 공개 예정과 종료 후 자동 등록

공개 예정 API는 현재 제목 분류 규칙으로 COVER/ORIGINAL이 확인된 공개 예약 영상만 제공합니다. 유형을 확정하지 못한 영상은 검토 후보에 남깁니다. YouTube API는 최초공개와 일반 예약 방송을 구분하는 전용 필드를 제공하지 않으므로 이 목록의 명칭은 YouTube 공개 예정입니다.

웹 수집기가 활성 상태이면 예약을 1분 간격으로 재확인합니다. 다른 수집 작업의 실행·잠금 경합·API 반영 지연에 따라 종료 감지가 늦어질 수 있습니다. 시작 후에도 예약 이력을 유지하며 actualStartTime·actualEndTime과 공개/종료 상태를 확인합니다. 단순히 예약 시각이 지났다고 종료로 판단하지 않습니다.

PREMIERE_AUTO_PUBLICATION_ENABLED=true·DISCOVERY_CLASSIFICATION_ALLOWED=true 및 기존 자동 공개 관리 설정이 모두 켜졌을 때 종료 후 자동 공개합니다. V32 운영 적용 후 활성화해야 합니다. 제목 분류 결과와 확인된 멤버 이름·별칭을 사용하며 채널 소유자만으로 참여자를 정하지 않습니다. 커버는 한 명 이상 확인된 멤버를 모두 등록하고 오리지널은 제목에 확인된 멤버가 한 명이며 공동 참여 표식이 없어야 합니다. 불명확한 유형·참여자는 PENDING 검토 후보로 남깁니다. 오리지널 영상 종류는 OTHER 초안값을 사용하고 원곡 등 미확정 정보는 관리자에서 보완합니다.

일반 업로드·최초공개 종료 커버는 제목에서 등록된 멤버 이름·별칭을 찾아 같은 멤버의 한글·영문 병기를 한 명으로 묶고, 확인된 여러 멤버도 모두 참여자로 등록해 자동 공개합니다. 크레딧의 괄호·이름 반복·Cover 앞뒤 위치는 참여자 판정 조건이 아닙니다. 서로 다른 멤버가 공유하는 별칭이나 미등록 외부 크레딧은 검토에 남깁니다. 참여자 순서는 기존 멤버 ID 조회 순으로 고정하며 채널 소유자만으로 참여자를 추가하지 않습니다. MEMBER 채널이면 소유자가 확인된 참여자 목록에 있어야 합니다. 등록·참여자 연결·등록 이력·원곡 보완 예약은 한 트랜잭션이며 멤버 버전·후보 상태·공개 중지·중복 영상을 재검사합니다. 일반 업로드의 기존 길이·공개/방송 상태 기준과 최초공개 종료 확인은 유지합니다.

정식 공개 전 초기 스키마 V1에 다인 커버 등록 함수를 통합하며 별도 V2 마이그레이션은 추가하지 않습니다. 새 DB는 V1 한 번으로 생성합니다. 기존 V1 DB에는 초기 SQL을 재실행하지 않고 `backend/tools/refresh_initial_schema.py`로 새 함수·권한만 추가합니다. 알려진 이전/현재 V1 체크섬 또는 검증된 V1 baseline만 허용하며, SQL 이력의 체크섬은 함수 추가와 같은 트랜잭션으로 현재 V1에 맞춥니다. 기존 데이터·테이블·시퀀스·version·멤버 초기값을 덮어쓰지 않습니다. 서비스 중지·검증한 DB 백업·이력 별도 보관이 선행돼야 하며 앱 기동에서 자동 처리하지 않습니다. 구 V1 백업도 원본 이력으로 복원한 뒤 공개 전 이 절차를 수행합니다. 기존 자동 등록 이력의 member_id는 첫 확인 멤버를 유지하고 전체 참여자는 song_member에 저장합니다. 신규 등록 규칙 이름 member-names-v2는 분류 규칙 식별자이며 DB 마이그레이션 버전이 아닙니다.

업로드 탐색에서 특정 채널이 API_HTTP_404·CHANNEL_UNAVAILABLE이면 그 채널 ID와 오류 코드를 기록하고 다른 채널을 계속 처리합니다. 실패가 하나라도 있으면 전체 실행 결과는 FAILED로 남기며 실패 채널의 탐색 완료 시각·커서는 성공으로 갱신하지 않습니다. 한도·시간 초과·저장소·잠금·응답 검증 오류는 기존처럼 전체 실행을 중단합니다. 채널을 자동 삭제·비활성화하거나 누락을 성공으로 숨기지 않습니다.

일반 업로드의 커버 자동 등록과 최초공개 종료 자동 등록은 확인된 참여자 크레딧·영상 표기와 정해진 원곡 크레딧 형식을 표시 제목에서 제거합니다. 영상 원본 제목은 별도 보존합니다. V33 이후 자동 등록한 커버는 곡 공개 후 별도 작업에서 원곡을 보완합니다. 설명란에 명시된 원곡 링크를 우선 확인하고, 링크가 없으면 가수 근거가 있는 경우에만 공식 발매 영상 후보를 조회해 한 건으로 확인될 때 연결합니다. 확인되지 않으면 공개 상태에서 원곡만 비워 둡니다. API 장애 시 한 시간 간격으로 최대 세 번 시도하며 관리자가 편집한 곡은 덮어쓰지 않습니다.

최초공개 시작 전 일정이 저장되지 않았더라도, 시작 후 처음 발견한 공개 영상의 YouTube API에 예약 시각·실제 시작 시각이 있으면 기존 일정 테이블에 함께 저장하고 종료 감시를 이어갑니다. 종료 후 처음 발견한 경우도 실제 종료 시각을 함께 저장해 다음 감시에서 자동 등록을 검사합니다. 시작·종료 시각은 후속 관측으로 초기화하지 않으며 진행 중 영상을 공개 예정 목록에 되돌리거나 곡으로 먼저 등록하지 않습니다. 예약 근거가 없거나 종료·유형·참여자가 확인되지 않은 영상은 기존 검토 흐름을 유지합니다.

등록은 예약 이력·최신 관측·활성 채널·멤버 버전·관리자 처리 상태를 DB에서 재검사하고 곡·영상·참여자·자동 등록 이력을 한 트랜잭션으로 저장합니다. 동일 영상의 재처리는 중복 곡을 생성하지 않습니다. 예약 캐시는 종료 시각·실제 시작 시각·예약 시각 순으로 확인되는 수명 기준 시각부터 30일 보관·백업 제외이며 등록 이력은 백업에 보존합니다. 프론트 응답 필드는 기존과 같습니다.

### 전체곡 분류·정렬 API

미분류 목록은 기존 GET `/api/v1/songs?sort=LATEST|OLDEST|VIEWS&size=20`을 사용합니다. 분류를 해제하면 이 목록을 첫 페이지부터 조회합니다. 최신순은 대표 영상 공개일·곡 ID 내림차순, 오래된순은 공개일·곡 ID 오름차순입니다. 인기순은 기존 공개 조회수 집계의 조회수 내림차순이며 미수집 `null`은 마지막, 동률은 공개일·곡 ID 내림차순입니다. 0회는 수집된 값으로 취급합니다.

GET `/api/v1/songs/groups`는 `groupBy=TYPE|MEMBER|ORIGINAL_ARTIST` 하나와 `sort=LATEST|OLDEST|VIEWS`(기본 LATEST)를 받습니다. 그룹 `size`는 1~10(기본 10), 그룹별 첫 곡 수 `songSize`는 1~20(기본 6)입니다. 응답의 `items[]`는 `{id,name,songs}`이며 `songs`는 기존 곡 페이지 `{items,nextCursor,hasNext,totalCount}`입니다. 최상위 `nextCursor/hasNext`는 다음 그룹을 조회합니다. 한 요청에서 모든 곡을 반환하지 않으며 최대 10그룹·그룹별 20곡으로 제한합니다.

각 섹션은 GET `/api/v1/songs/groups/{groupId}/songs`로 추가 조회합니다. 같은 `groupBy/sort`와 해당 그룹의 `songs.nextCursor`를 보내며 `size`는 1~50(기본 20)입니다. 최상위 그룹 커서와 섹션의 곡 커서는 서로 바꿀 수 없습니다. 각 그룹의 커서를 별도로 보관합니다.

- TYPE의 ID는 ORIGINAL/COVER이며 오리지널, 커버 순입니다.
- MEMBER의 ID는 멤버 UUID이며 확정된 각 멤버 그룹에 포함합니다. 기존 멤버 목록과 같은 활동 상태·기수·표시 순서·데뷔일·정규화 이름(C 정렬)·ID 순입니다. 외부 참여자는 멤버 그룹으로 만들지 않습니다.
- ORIGINAL_ARTIST는 오리지널곡이 있으면 ORIGINAL(오리지널) 그룹을 맨 위에 제공합니다. 이후 아티스트 UUID 그룹은 기존 공개 조건을 만족하는 고유 커버곡이 2곡 이상인 원곡 가수만 개별 그룹으로 만듭니다. 정규화 이름(C 정렬)·ID 순이며 동명이인도 ID로 구분합니다.
- 원곡 가수당 공개 커버곡이 1곡이거나 원곡·가수 연결이 없는 커버곡은 OTHERS(기타) 그룹으로 묶어 마지막에 제공합니다. 복수 원곡 가수 중 개별 그룹 대상과 1곡 가수가 함께 있으면 그 곡은 개별 그룹과 기타 양쪽에 포함합니다.
- 복수 멤버·원곡 가수 곡은 각 해당 그룹에 포함하며 같은 그룹 안에서는 곡 ID로 한 번만 반환합니다. 빈 그룹은 반환하지 않습니다. 그룹 내부 정렬에는 그룹 표시 순서가 영향을 주지 않습니다.

요청 예시는 다음과 같습니다.

```http
GET /api/v1/songs?sort=OLDEST&size=20
GET /api/v1/songs/groups?groupBy=TYPE&sort=LATEST&size=2&songSize=6
GET /api/v1/songs/groups?groupBy=MEMBER&sort=VIEWS&size=5&songSize=6
GET /api/v1/songs/groups?groupBy=ORIGINAL_ARTIST&sort=OLDEST&size=10&songSize=6
GET /api/v1/songs/groups/ORIGINAL/songs?groupBy=ORIGINAL_ARTIST&sort=VIEWS&size=20
GET /api/v1/songs/groups/OTHERS/songs?groupBy=ORIGINAL_ARTIST&sort=OLDEST&size=20
```

추가 조회에서는 직전 응답의 커서를 URL 인코딩해 그대로 전달합니다. 잘못된 분류·정렬·그룹 ID 형식·개수·커서 또는 다른 분류·정렬·그룹·페이지 종류의 커서는 400 INVALID_CATALOG_QUERY입니다. 조회수 인기순은 집계 교체 시 그룹·곡 커서 모두 409 VIEW_PUBLICATION_CHANGED이며 해당 분류를 첫 페이지부터 재조회합니다. 유효한 그룹 ID여도 공개 곡이 없거나 커버곡 2곡 미만인 개별 가수는 404 CATALOG_NOT_FOUND입니다. 그룹 목록 자체가 비면 200과 빈 items입니다. size는 커서 조회 사이에 변경할 수 있습니다.

그룹 기준은 요청마다 현재 공개 카탈로그로 계산합니다. 곡 공개·연결·이름·멤버 표시 순서 변경이 요청 사이에 발생하면 그룹 구성·위치와 곡 수가 달라질 수 있으므로 분류를 다시 선택할 때는 커서를 버리고 새로 조회합니다. 같은 응답의 그룹·곡·totalCount·조회수 집계는 한 DB 스냅샷을 사용합니다. 익명 조회이며 공개 GET에 CSRF는 필요하지 않습니다. OpenAPI 검증 산출물은 backend/build/openapi/stelody-openapi.json입니다.

원곡 가수별 분류의 ORIGINAL·가수별·OTHERS 그룹 모두 선택한 정렬과 독립 곡 커서를 사용합니다. ORIGINAL 그룹은 곡이 없으면 생략합니다. 해당 분류의 커서 형식은 v2이며 이전 v1 커서는 400 INVALID_CATALOG_QUERY로 거부하므로 처음부터 재조회합니다. TYPE·MEMBER 커서 형식은 v1입니다.


### 멤버별 곡의 참여 인원 필터

GET `/api/v1/members/{id}/songs`의 `participation`은 ALL(전체), SOLO(개인), MULTIPLE(다인)입니다. 개인은 멤버·외부 아티스트의 확정 참여자가 합계 1명, 다인은 2명 이상입니다. 미확정 참여자는 합계에서 제외하며 해당 멤버의 확정 참여·기존 공개 조건을 만족하는 곡만 반환합니다. type=COVER 및 LATEST·OLDEST·RELEVANCE·VIEWS 정렬과 조합할 수 있고 totalCount와 모든 커서 페이지에 동일하게 적용합니다.

participation을 생략하면 기존 multipleParticipants·collaboration을 사용하며 모두 생략하면 ALL입니다. 기존 false는 ALL, true는 MULTIPLE입니다. 함께 보내면 같은 의미만 허용하고, SOLO에서는 기존 불리언을 생략합니다. 기존 두 불리언을 함께 지정하면 값이 같아야 합니다. 충돌 시 400 INVALID_CATALOG_QUERY와 충돌 필드의 CONFLICTING_FILTER를 반환합니다. 잘못된 participation은 같은 오류 코드와 participation 필드의 INVALID_VALUE입니다.

```http
GET /api/v1/members/{id}/songs?type=COVER&participation=ALL&sort=LATEST
GET /api/v1/members/{id}/songs?type=COVER&participation=SOLO&sort=OLDEST
GET /api/v1/members/{id}/songs?type=COVER&participation=MULTIPLE&sort=VIEWS
```

참여 인원·멤버·곡 유형·정렬을 바꾸면 기존 커서는 400 INVALID_CATALOG_QUERY이며 첫 페이지부터 다시 조회합니다. ALL·MULTIPLE은 같은 의미의 기존 불리언 커서와 호환됩니다. VIEWS에서 조회수 집계가 바뀌면 기존과 같이 409 VIEW_PUBLICATION_CHANGED입니다. 요청 예시의 {id}에는 멤버 UUID를 사용합니다.

멤버의 공개 주소는 응답의 `slug`로 만듭니다. `GET /api/v1/members/by-slug/{slug}`로 상세를 조회한 뒤 반환된 `member.id`로 기존 곡 목록 API를 호출합니다. slug는 소문자 영문으로 시작하는 소문자·숫자·하이픈 1~40자이며, 일치하는 주소가 없으면 404입니다. 기존 UUID 상세·곡 목록 API와 커서는 계속 지원합니다. V34는 기존 15명의 영문 주소를 지정하며 미지정 멤버는 null입니다. 관리자 입력란은 추가하지 않습니다. 프론트는 UUID 주소에 접속하면 slug 주소로 전환하고 검색 조건과 해시를 보존합니다.

공개 곡 주소는 카드의 `youtubeId`를 사용한 `/songs/{youtubeId}`입니다. `GET /api/v1/songs/by-youtube/{youtubeId}`는 기존 UUID 상세와 같은 응답을 반환하며 대소문자를 구분하는 영문·숫자·밑줄·하이픈 11자만 허용합니다. 형식 오류·미등록 영상·비공개 곡은 404 `CATALOG_NOT_FOUND`입니다. 대표 영상 교체 후에도 이전 영상과 곡의 연결이 DB에 남아 있으면 이전 영상 주소로 조회할 수 있습니다. 응답의 `youtubeId`는 항상 현재 대표 영상 ID이며 기존 UUID 주소와 이전 영상 주소는 프론트에서 현재 대표 영상 주소로 전환하고 검색 조건·해시를 보존합니다. 조회수·즐겨찾기·플레이리스트·관리자 API는 기존 곡 UUID를 유지합니다. 이 곡 주소 변경 자체에는 새 식별자·DB 마이그레이션이 필요하지 않습니다.

플레이리스트 주소는 `/library/playlists/{publicId}`입니다. V35는 기존 목록에 대소문자를 구분하는 영문·숫자 10자 `publicId`를 발급하고 이후 생성 시에도 DB 기본값으로 자동 발급합니다. 무작위 후보가 중복되면 다시 발급하며 고유 인덱스로 동시 충돌을 방지합니다. 이름·순서·곡 변경이나 YouTube 내보내기로 주소가 바뀌지 않습니다. 생성·목록·상세·변경 응답에 같은 `publicId`를 반환합니다. `GET /api/v1/me/playlists/by-public-id/{publicId}`는 로그인한 소유자만 기존 UUID 상세와 같은 응답을 읽을 수 있으며 형식 오류·없는 목록·다른 사용자 목록은 모두 404 `PLAYLIST_NOT_FOUND`입니다. 세션 없음·만료는 기존 401, 저장소 장애는 기존 개인 API 계약을 유지합니다. 주소 ID는 공유 권한이 아닙니다. 기존 UUID API·항목·수정·삭제·내보내기·version·커서 계약은 유지하며 프론트는 UUID 화면 주소의 상세·이름 변경·내보내기 경로를 짧은 주소로 전환합니다. 이때 쿼리·해시와 내보내기 요청 ID·작업 ID는 보존합니다. V35를 배포 전에 적용하고 백업·복원 지원 버전도 함께 갱신해야 합니다.

정각 조회수 수집에서 제외되는 외부·Topic 채널의 등록 영상도 별도 작업이 원본 제목·공개일·썸네일·길이·공개 상태·임베드 가능 여부를 갱신합니다. 매시간 최대 50개 중 마지막 확인이 24시간 이상 지난 영상을 YouTube에서 다시 확인하며, 관리자 편집 정보와 조회수 기록은 보존합니다. 채널의 신규 영상 탐색은 활성화하지 않습니다. 백업 원본 정보의 30일 보관 기준과 B2 업로드 시 최소 5일 잔여 기간 검사는 유지합니다.


### 검토 후보 캐시의 복원 후 재조회

수집·예약 수집과 `DISCOVERY_ENABLED=true`가 켜져 있으면 기동 3분 후 및 이후 1시간 간격으로 캐시 4개 필드가 모두 비어 있는 기존 미등록 후보를 최대 50개씩 YouTube에서 다시 조회합니다. 신규 업로드 탐색·분류·자동 공개와 독립적인 메타데이터 복구입니다. 대기·제외 결정과 메모는 바꾸지 않으며 등록 완료 후보는 제외합니다. 채널·후보 버전·원본 공백 상태를 재검사해 동시 관리자 편집을 덮어쓰지 않습니다. API 실패·채널 불일치 시 확인 시각을 꾸미지 않고 다음 실행에서 재시도합니다. 비공개·접근 불가 영상은 API가 반환한 공개 상태를 반영하고 원본 관측 시각은 연장하지 않습니다. 재조회 전에는 후보 제목·썸네일이 비어 있을 수 있으며 검토에 사용할 새 원본 정보가 없는 상태입니다. 만료 정리는 원본 캐시가 있는 후보에만 적용해 복원된 관리자 결정을 변경하지 않습니다.

조회수 정각 수집은 등록된 모든 영상을 YouTube 영상 ID로 조회하며 채널 연결·종류·수집 활성화 여부를 요구하지 않습니다. 채널 미연결 영상도 표본·일별 조회수·공개 집계에 포함하고 채널을 자동 연결하지 않습니다. 연결된 채널이 있으면 API 응답의 채널 일치 검사는 유지합니다. 수집 대상 스냅샷의 빈 채널 값은 미연결을 의미하며 저장 시 현재 연결과 다시 비교합니다. 신규 업로드 탐색 범위는 기존 활성 GROUP/MEMBER 채널로 유지합니다. 기존 기록이 없는 영상은 다음 실제 관측부터 기록하며 과거 조회수는 생성하지 않습니다.

### 영상별 상세 정보

`GET /api/v1/songs/{id}`와 `GET /api/v1/songs/by-youtube/{youtubeId}`의 `representativeVideo`, `selectedVideo`, `videos[]`는 각 영상의 `publishedAt`, `viewCount`, `viewsObservedAt`을 제공합니다. 공개일은 해당 영상의 관리자 확정 값, 없으면 수집한 공개일입니다. 조회수·확인 시각은 현재 정각 공개 집계와 추가 관측 중 더 나중의 실제 관측을 사용하고 조회수 감소도 반영합니다. 미래·30일 초과·이용 불가 추가 관측은 사용하지 않으며, 미수집 값은 두 필드 모두 `null`입니다. 다른 영상의 값을 대신 쓰거나 합산하지 않습니다.

일반 영상과 3D 영상이 한 곡에 연결되어 있으면 `song`의 제목·원곡·참여자 등 공통 정보와 대표 영상 기준 값은 유지합니다. 화면에서 재생하는 영상의 공개일·조회수는 `selectedVideo`를 사용합니다. 주소로 지정한 영상의 재생이 불가능해 대표 영상으로 대체됐다면 `selectedVideo`의 ID와 값도 함께 대표 영상 기준이 됩니다. 원래 영상의 정보는 공개 조건을 만족하는 동안 `videos[]`에 남습니다.

예: `GET /api/v1/songs/by-youtube/{3D영상ID}` → `selectedVideo`의 값을 표시하고, `GET /api/v1/songs/{song.id}/milestones?youtubeId={selectedVideo.youtubeId}&size=20`으로 같은 영상의 달성 이력을 조회합니다. 영상 전환 시 이전 영상의 커서는 버리고 첫 페이지부터 조회합니다. 상세·이력 조회 자체는 YouTube 수집을 실행하지 않습니다.

### 곡별 달성 이력

`GET /api/v1/songs/{id}/milestones?size=20`은 공개 곡의 **현재 대표 영상**에 대해 달성 목표(`target`)·서버 확인 시각(`detectedAt`)을 반환합니다. `youtubeId`를 추가하면 해당 곡에 연결된 공개 영상의 이력을 별도로 조회합니다. 실제 달성 날짜가 아닙니다. 10만 회부터 10만 회 간격이며 목표 내림차순입니다. 첫 관측은 기준점만 만들고 이전 달성일·이미 삭제된 기록을 복원하지 않습니다. 새 관측에서 여러 단계를 넘으면 모두 기록합니다. 조회수 감소나 재수집에도 보관 중인 같은 영상·목표는 중복 기록하지 않습니다.

응답은 `{songId, videoId, youtubeId, retentionMonths: 36, checkedAt, items: [{target, detectedAt}], hasNext, nextCursor}`입니다. `size` 기본 20·범위 1~100, 다음 페이지는 같은 `youtubeId`와 받은 `nextCursor`를 그대로 전달합니다. 다른 곡 커서·잘못된 size/커서·11자 YouTube ID 형식 오류는 400 `INVALID_MILESTONE_QUERY`, 대표 영상 변경 또는 선택한 영상이 다른 커서는 409 `MILESTONE_VIDEO_CHANGED`이므로 처음부터 조회합니다. `youtubeId`를 명시한 영상은 대표 영상이 변경돼도 해당 곡에 공개 연결되어 있으면 같은 커서로 계속 조회할 수 있습니다. 다른 곡에 속한 영상·비공개·미등록 영상과 일반 공개 카탈로그 조건에 맞지 않는 곡은 404 `CATALOG_NOT_FOUND`입니다. 기록 없음은 200·빈 items·hasNext=false·nextCursor=null이며 DB 오류를 빈 결과로 바꾸지 않습니다. 익명 읽기 전용·no-store이며 조회 중 YouTube API 호출이나 수집을 실행하지 않습니다.

달성 감지와 기존 적응형 추가 수집은 공개 곡에 연결된 각 공개 영상에 대해 독립적으로 수행합니다. 추가 수집은 기존처럼 분당 최대 50개·기존 수집 잠금·실패 대기·호출 예산을 공유합니다. 처음 감지를 시작한 영상은 현재 관측을 기준점으로 잡으며 과거 달성 이력을 만들지 않습니다. 메인 임박·달성 소식, 곡 목록 정렬과 급상승은 계속 대표 영상 기준이므로 일반/3D 영상 때문에 한 곡이 중복 노출되지 않습니다.

달성 이력만 UTC 달력 기준 36개월 보관하며, 조회 시에도 만료·미래 기록을 제외합니다. 원본 조회수 표본·관측 상태의 30일 보관과 메인 소식의 최근 24시간·최신 10곡 정책은 유지합니다. DB 스키마·권한 변경은 없고 기존 백업에서 이력은 계속 제외됩니다. 복원 후 과거 이력은 복구되지 않습니다. YouTube가 안내하는 36개월 보관은 별도 승인된 API 클라이언트에 적용되는 조건이므로 장기 보관 사용 사례에 대한 문의·승인 상태를 별도로 확인해야 합니다.

### 서버 생존 확인과 DB 준비 상태

- `GET /actuator/health/liveness`: 프로세스 생존 상태만 확인합니다. DB 연결을 조회하지 않으며 Render의 Health Check Path에는 이 경로를 사용합니다. DB 일시 장애가 서버 재시작으로 이어지지 않게 합니다.
- `GET /actuator/health/readiness`: 요청 처리 준비 상태와 DB 연결을 확인합니다. DB 장애는 503으로 반환하며, 생존 확인이 200이어도 서비스가 정상이라는 의미는 아닙니다.
- 기존 `/actuator/health`의 DB 포함 종합 상태는 유지합니다. 세 경로 모두 익명 GET만 허용하고 내부 구성·오류 원문은 응답에 노출하지 않습니다.
- 이 코드가 배포되어 새 경로가 200을 반환하는 것을 확인한 뒤 Render의 Health Check Path를 `/actuator/health/liveness`로 변경해야 합니다. 코드 배포 전에 설정을 바꾸면 404로 배포가 실패할 수 있습니다. DB 장애 자체를 해결하는 변경은 아니며 readiness 및 DB 오류 감시는 계속 필요합니다.

### 백엔드 보안 패치 의존성

Spring Boot 4.1.1의 기존 의존성 계열을 유지하면서 `build.gradle`의 BOM 속성으로 Tomcat `11.0.29`, Jackson 2 `2.21.9`, Jackson 3 `3.1.9`를 적용합니다. Jackson 개별 모듈을 따로 지정하지 않고 두 BOM을 함께 갱신해 OAuth·OpenAPI의 Jackson 2와 API·수집기의 Jackson 3 버전 정합성을 유지합니다. 향후 Spring Boot 업그레이드 시 기본 관리 버전과 비교해 이 재정의의 유지·제거를 검토합니다.

근거: [Tomcat 보안 공지](https://tomcat.apache.org/security-11.html), [Jackson 2.21.9](https://github.com/FasterXML/jackson/wiki/Jackson-Release-2.21.9), [Jackson 3.1.9](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.1.9). 의존성 검사 결과는 조회 시점의 알려진 권고에 한정되며, 보안 취약점이 전혀 없다는 보장은 아닙니다.

### API 명세 접근 권한

`prod` 또는 `render` 환경의 OpenAPI·Swagger는 로그인한 현재 ADMIN만 조회할 수 있습니다. 계정 정지·권한 변경·세션 절대 만료도 일반 API와 동일하게 확인합니다. 개발·로컬·테스트에서는 명시적으로 활성화한 명세를 공개하며, 운영 프로필과 함께 활성화하면 운영 제한이 우선합니다. CI의 테스트 프로필 명세 생성은 유지합니다. 기본/비활성 환경의 명세와 모든 명세 수정 요청은 차단합니다.

### 공개 API 요청량 제한

IP 기준 60초 창에서 로그인 시작·CSRF 조회는 합산 30회, 공개 곡/멤버/그룹 목록·검색·메인 소식은 합산 120회입니다. 초과 시 `429 RATE_LIMIT_EXCEEDED`, 남은 대기 초의 `Retry-After`, `Cache-Control: no-store`를 반환하며 DB/세션 접근 전에 중단합니다. OAuth 콜백·헬스 체크·YouTube 알림·개인 API·변경 요청은 대상이 아니며 기존 CSRF·인증 검증은 유지합니다.

최대 10,000개 창에 원본 IP 대신 프로세스별 임의 키로 HMAC한 값을 보관하고 60초 후 만료합니다. 상한 도달 시 활성 창을 임의 제거하지 않고 새 창을 429로 거절합니다. 인스턴스별 메모리 제한이므로 다중 인스턴스에서는 공유 저장소 또는 엣지 제한이 필요합니다. 테스트 프로필은 기본 비활성, 실제 서버는 기본 활성입니다(`stelody.security.request-limit.enabled`).

Vercel Routing Middleware가 플랫폼의 `x-vercel-forwarded-for`를 확인해 시간·IP·메서드·경로를 HMAC-SHA256으로 서명하며, 백엔드는 60초 이내 서명만 인정합니다. 사용자가 보낸 `X-Stelody-Client-*`는 덮어쓰고 임의 `X-Forwarded-For`는 신뢰하지 않습니다. `render` 프로필과 플랫폼 `RENDER=true`가 함께 있을 때만 서명 없는 직접 요청에 Render 관리 Cloudflare ingress의 `CF-Connecting-IP`를 사용합니다. 다른 환경은 소켓 주소만 사용하며 다른 프록시로 옮길 때 이 신뢰 설정을 재검토해야 합니다.

배포 전 Vercel **서버 런타임 환경 변수**와 Render에 동일한 base64 인코딩 32바이트 `PROXY_IDENTITY_SECRET`를 설정해야 합니다. `VITE_*` 변수·Git·브라우저에는 넣지 마세요. 키가 잘못되거나 없는 Render 배포는 시작을 거부하고, Vercel의 제한 대상 API는 503으로 실패합니다. 양쪽 키를 먼저 설정하고 프론트→백엔드 순으로 배포한 뒤 일반 API·OAuth 왕복·429를 확인합니다. 기존 백엔드는 추가 서명 헤더를 무시하므로 프론트 선배포가 가능하며, 이를 통해 백엔드가 먼저 Vercel 프록시 주소를 사용자 IP로 합산하는 과도기를 피합니다. 로컬 Vite 프록시는 로컬 IP 제한만 사용합니다. 키·서명·원본 IP를 로그에 추가하지 마세요.

### 자동 검색 노출 확인

`SEARCH_CHECK_ENABLED=true`와 기존 `YOUTUBE_API_KEY`를 설정하면 공개 곡 상세(`GET /api/v1/songs/{id}`, `/api/v1/songs/by-youtube/{youtubeId}`) 조회에 성공했을 때 해당 곡만 백그라운드 점검합니다. 기본 비활성이며 Collector 전용 프로파일에서는 실행하지 않습니다. 정기 순회·전체 목록 조회는 점검을 시작하지 않습니다. 상세 응답은 저장된 `searchHelp`로 즉시 반환하고 이번 점검 결과는 이후 조회에서 확인합니다.

- 검색어는 권장 검색어(없으면 `확정 멤버 이름들 곡명`, 3명 이상이면 `스텔라이브 곡명`), 대표 영상 원본 제목 두 가지입니다. 원본 제목이 없으면 곡명을 사용하며 같은 검색어는 중복 호출하지 않습니다. 한국 지역·한국어 관련성·관련도순 영상 검색 상위 50개에서 현재 대표 YouTube 영상 ID를 찾고, 어느 검색어에서든 발견되면 정상으로 판정해 나머지 검색은 생략합니다. 채널 필터·추가 페이지 조회는 없습니다.
- 업로드 후 대기 시간은 없습니다. 최근 24시간 안에 시도한 곡은 저장 결과를 재사용합니다. 모두 조회에 성공한 점검에서 3회 연속 누락되면 `DIFFICULT`, 발견하면 `NORMAL`로 복구합니다. `DIFFICULT` 전환 시 권장 검색어가 비어 있으면 자동 검색어를 저장합니다. 응답 오류·시간 초과·한도 소진은 누락 횟수와 공개 확인 시각에 반영하지 않습니다. 이는 검색 노출 휴리스틱이며 YouTube의 제재·서치밴 확정이 아닙니다.
- 동일 인스턴스의 대기·실행 중 요청은 곡별로 합치고, DB의 곡별 세션 잠금과 점검 시각으로 여러 인스턴스·재시작 후의 중복 호출도 막습니다. 단일 실행 스레드와 최대 64건의 대기열을 사용합니다. 대기열이 가득 차면 상세 조회는 정상 응답하며 다음 선택 때 다시 접수할 수 있습니다. 점검 실패도 마지막 시도부터 재점검 간격을 적용합니다.
- 하루 40회라는 자체 제한은 없습니다. `SEARCH_CHECK_DAILY_LIMIT` 기본값 `0`은 자체 제한 없음이며 필요할 때 양수로 제한할 수 있습니다. 실제 Google 할당량 초과 응답을 받으면 다음 미국 태평양 시간 날짜까지 검색 점검을 중단합니다. 호출 수·중단 상태는 DB에 보관하고 검색 API 자동 재시도는 하지 않습니다. 호출 직전 사용량을 예약하므로 실패·예약 직후 중단도 포함합니다. 다른 기능과 같은 Google 프로젝트의 실제 할당량은 공유됩니다.
- `SEARCH_CHECK_CONSECUTIVE_MISSES`(기본 3, 2~10), `SEARCH_CHECK_INTERVAL`(기본 24h, 최소 1시간)로 조절합니다. 곡 버전·대표 영상·검색어가 바뀌면 다음 점검에서 누락 연속 횟수를 초기화합니다. 점검 중 편집·공개 해제는 이전 결과로 덮어쓰지 않습니다. 검색 결과 본문은 저장하지 않으며 점검 상태 테이블에는 검색어 해시만 저장합니다.
- V2로 점검 상태·일일 호출/할당량 중단 상태 테이블을 추가합니다. 공개 API 형식과 기존 `searchHelp.visibility`·`checkedAt`은 유지합니다. 기존 squashed V1 및 V2 백업·복원을 모두 지원하며 점검 상태와 호출 기록도 보존합니다. 운영 활성화는 별도입니다.
