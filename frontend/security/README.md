# API 프록시 요청 출처 검증

`middleware.ts`는 기존 API rewrite를 유지하면서 제한 대상 GET에 플랫폼 확인 IP의 HMAC 서명을 추가합니다. 배포 전에 Render와 동일한 base64 인코딩 32바이트 `PROXY_IDENTITY_SECRET`를 Vercel의 **서버 런타임 환경 변수**로 설정하세요. `VITE_` 접두사나 소스에 저장하지 마세요. 키 누락·오류·유효하지 않은 플랫폼 IP이면 제한 대상 API에 503을 반환합니다. OAuth 콜백은 서명 대상이 아닙니다. 양쪽에 키를 먼저 설정하고 프론트를 먼저 배포한 뒤 백엔드를 배포해야 하며 로컬 Vite에서는 이 서버 미들웨어가 실행되지 않습니다.

백엔드의 요청량 제한은 로그인·CSRF 30회/60초, 공개 목록·검색 120회/60초입니다. 브라우저 응답에 IP 서명이나 공유키를 넣지 않으며 모든 Set-Cookie는 기존 rewrite가 그대로 전달합니다. 위조된 사용자 헤더를 신뢰하지 않도록 이 미들웨어는 Vercel 관리 ingress에서만 사용합니다.

## 운영 실패 단계 확인

503의 기존 `code: PROXY_IDENTITY_UNAVAILABLE`는 유지하며 `stageCode`에 아래 고정 코드만 추가합니다. 런타임 오류 로그도 해당 코드 문자열 하나만 기록합니다. 원본 예외·키·서명·IP·요청 헤더는 기록하지 않습니다.

| stageCode 접미사    | 실패 단계                                |
| ------------------- | ---------------------------------------- |
| ENV_MISSING         | 런타임 공유키가 없거나 빈 문자열         |
| KEY_BASE64          | Base64 디코딩 실패                       |
| KEY_LENGTH          | 디코딩 결과가 32바이트가 아님            |
| PLATFORM_IP_MISSING | Vercel 확인 IP 헤더가 없음               |
| PLATFORM_IP_INVALID | Vercel 확인 IP가 유효한 숫자 주소가 아님 |
| HMAC_IMPORT         | Web Crypto 키 가져오기 실패              |
| HMAC_SIGN           | HMAC 서명 생성 실패                      |
| REQUEST_HEADERS     | 서명 헤더 구성 실패                      |
| NEXT                | 미들웨어 요청 전달 응답 생성 실패        |
| UNEXPECTED          | 위 단계 밖의 예외                        |

모든 접미사 앞에는 `PROXY_IDENTITY_`가 붙습니다. 서명 메시지·알고리즘과 백엔드 API 계약은 변경하지 않습니다. 서명 생성 이전의 503만으로 양쪽 키 일치 여부를 판단하지 않습니다. 운영에서 이 코드를 확인한 뒤 해당 단계의 원인을 수정하고 목록·검색·급상승·CSRF 응답을 다시 확인합니다. 요청 헤더를 출력하는 디버그 코드나 IP 헤더 대체 경로는 추가하지 않습니다.
