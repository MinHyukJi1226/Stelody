# 로컬 개발 환경

운영 Vercel·Render·Supabase는 변경하지 않습니다. 로컬 프론트는 개발 백엔드(8080), 개발 백엔드는 전용 PostgreSQL(15432)에 연결합니다. 기존 `infra/compose.yml`의 5432 DB·볼륨도 건드리지 않습니다.

저장소 루트에서 `sh backend/tools/run-development.sh`를 실행합니다. Docker와 Java 21이 필요합니다. 개발 DB는 `stelody-development` Compose 프로젝트의 별도 볼륨에 유지됩니다. 서버 종료는 실행 터미널에서 Ctrl+C, DB 중지는 `docker compose -f infra/development/compose.yml stop`입니다. 다음 실행 시 자료는 유지되며 초기화·볼륨 삭제는 자동으로 실행하지 않습니다.

로컬 `frontend/.env.local`에 다음을 지정하고 프론트를 실행하거나 재시작합니다. Vercel용 `vercel.json`은 변경하지 않습니다.

```env
VITE_API_BASE_URL=/api/v1
API_PROXY_TARGET=http://localhost:8080
```

`http://localhost:5173/api/...` 요청은 로컬 백엔드로 전달됩니다. `/actuator/health`와 `/v3/api-docs`는 8080에서 확인할 수 있습니다. 개발 프로필은 DB를 루프백 주소로 고정하고 수집·Hub 구독·자동 공개·내보내기 실행·외부 탈퇴 기록을 끕니다. 쿠키의 Secure·HttpOnly·SameSite는 기본 보호 설정을 유지합니다.

Google 로그인을 테스트하려면 무시되는 `backend/.env.development.local`에 `GOOGLE_CLIENT_ID`·`GOOGLE_CLIENT_SECRET`만 지정합니다. 실행 스크립트가 `google` 프로필을 추가하며 콜백은 `http://localhost:5173/api/v1/auth/callback/google`입니다. 해당 URI가 Google에 등록되어 있어야 하고 인증 시작과 콜백은 같은 localhost 프론트 주소를 이용해야 합니다. 운영 사용자·세션·OAuth 토큰은 개발 DB로 복사하지 않습니다. 개발 계정은 운영 계정과 별개입니다.

기본 DB는 초기 마이그레이션의 기초 자료만 포함합니다. 운영 곡 자료나 회원 자료를 자동 복사하지 않습니다. 개발 프론트가 새 API를 확인하려면 해당 기능이 포함된 브랜치에서 백엔드를 실행해야 합니다. dev에 아직 병합하지 않은 PR의 기능은 dev 서버에 자동 포함되지 않습니다.

급상승·조회수 임박/달성 API는 개발 프로필에서 조회를 활성화합니다. 수집기·예약 수집은 계속 비활성이라 외부 YouTube 호출은 발생하지 않습니다. 개발 DB로 복사한 실제 관측을 표시합니다. 급상승은 development 전용 `stelody.statistics.snapshot-mode=true`로 복사한 집계를 시간이 지나도 표시하고 원래 `referenceAt`을 유지합니다. 미래 시각은 계속 차단하며 prod/render가 함께 켜져 있거나 다른 프로필에서는 이 옵션이 무효라 운영의 1시간 유효 기간을 유지합니다. 조회수 소식은 기존 2시간 이내 관측 조건을 유지하므로 오래되면 PENDING이 될 수 있으며 실제 자료를 갱신해야 합니다.
