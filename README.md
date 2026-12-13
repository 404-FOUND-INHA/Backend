# Smart Library Backend

404-FOUND 팀의 스마트 도서관 백엔드 서버.

## Tech Stack
Java 17 · Spring Boot 4 · Spring Data JPA · Spring Security · PostgreSQL · Flyway · Gradle

## 시작하기
```bash
cp .env.example .env     # DB 정보 등 값 채우기
docker compose up -d      # 로컬 PostgreSQL + Redis 실행 (.env 의 DB_*, REDIS_* 값 사용)
./gradlew bootRun
```
스키마 변경은 `src/main/resources/db/migration` 의 Flyway 파일(`V{n}__설명.sql`)로만 한다.

`.env` 의 `JWT_SECRET` 은 32바이트 이상의 임의 문자열로 바꾼다 (`openssl rand -base64 48`). 비어 있거나 짧으면 앱이 기동하지 않는다.

로그인 세션과 Refresh Token 은 Redis 에 저장한다(TTL 로 자동 만료). Redis 가 꺼져 있으면 로그인·토큰 검증이 실패하므로 `docker compose up -d` 로 함께 띄워야 한다.

### 개발용 시드 데이터
`.env` 에 `spring.profiles.active=dev` 가 있으면 기동 시 샘플 서가·도서·계정이 들어간다 (`src/main/resources/db/seed/`).

| 계정 | 비밀번호 | 권한 |
| --- | --- | --- |
| `librarian@example.com` | `Password1234!` | 사서 (LIBRARIAN) |
| `worker@example.com` | `Password1234!` | 근로생 (STUDENT_WORKER) |

## 배포
EC2 + Docker Compose 배포 절차는 [docs/DEPLOY.md](docs/DEPLOY.md) 를 본다. 운영 환경변수 예시는 `.env.prod.example`.

## API
모든 응답은 `{ "success": true, "data": ... }`, 에러는 `{ "code", "message", "errors" }` 형식이다.
로그인 후 받은 `accessToken` 을 `Authorization: Bearer {token}` 으로 보낸다.

| Method | Endpoint | 권한 |
| --- | --- | --- |
| POST | `/api/auth/signup` · `/login` · `/refresh` | 공개 (가입 시 `requestedRole`·`zone` 선택, 사서는 승인 후 권한 부여) |
| GET | `/api/auth/zones` | 공개 (회원가입용 자료실 목록) |
| POST | `/api/auth/logout` | 로그인 |
| GET · DELETE | `/api/users/me` | 로그인 |
| GET | `/api/users/librarian-requests` | 사서 (승인 대기 중인 사서 권한 신청) |
| PUT | `/api/users/{id}/librarian-request` | 사서 (`APPROVE` / `REJECT`) |
| GET | `/api/shelves` · `/{id}` · `/{id}/books` · `/api/maps` | 로그인 |
| PUT | `/api/shelves/{id}` | 사서 |
| GET | `/api/books` · `/{id}` · `/{id}/histories` | 로그인 |
| POST | `/api/books` | 사서 |
| PATCH | `/api/books/{id}` | 로그인 |
| GET · POST | `/api/books/{id}/condition-reports` | 로그인 (근로생도 등록 가능) |
| GET | `/api/evaluation/settings` | 로그인 (근로생은 읽기 전용) |
| PUT | `/api/evaluation/settings` | 사서 |
| POST | `/api/evaluation/settings/preview` | 로그인 (저장하지 않은 기준의 예상 폐기 검토 후보 수, 저장 안 함) |
| GET | `/api/scan-sessions/{id}/reviews` | 로그인 (검토 필요 관측 목록·진행 현황) |
| PUT · DELETE | `/api/scan-sessions/{id}/observations/{observationId}/review` | 사서 (검토 저장·취소) |
| POST | `/api/scan-sessions/{id}/finalize` | 사서 (검토 완료·오배치 이동 완료 후 회차 확정, BOOK 반영. 이동 완료 도서는 정상 배치 서가로) |
| POST | `/api/scan-sessions/{id}/jev-evaluations` | 사서 (점검 확정된 회차의 도서를 JEV 에 평가시켜 결과 저장, 재호출 안전) |
| GET | `/api/scan-sessions/{id}/missing-candidates` | 로그인 (소재불명 후보 목록) |
| PUT | `/api/missing-candidates/{id}/review` | 로그인 (현장 확인 결과 기록). `FOUND`(찾아서 정상 배치)는 사서만 가능하며 도서를 정상 배치 서가·정상 상태로 함께 바꾼다 |
| POST | `/api/scan-sessions/{id}/evaluations` | 사서 (확정된 회차의 도서별 종합 점수·폐기 검토 후보 판정과 선정 근거 저장, 재실행 시 달라진 결과만 갱신) |
| GET | `/api/scan-sessions/{id}/evaluations` | 로그인 (종합 평가 목록·현황, 판정·점수 필터, 점수 높은 순) |
| GET | `/api/scan-sessions/{id}/disposal-candidates` | 로그인 (폐기 검토 후보 목록, 서가 위치 포함) |
| GET | `/api/scan-sessions/{id}/disposal-candidates/by-shelf` | 로그인 (서가별 폐기 검토 후보, 3D 시각화용, `shelfId` 선택) |
| PUT | `/api/evaluations/{evaluationId}/disposal-decision` | 사서 (폐기 검토 후보 조치: `DISPOSE`·`KEEP`·`HOLD`, 메모) |
| GET | `/api/disposal-decisions` | 로그인 (폐기 조치 목록, `decision`·`zone` 필터, 최근 조치 순) |
| GET · PUT | `/api/scan-sessions/{id}/observations/{observationId}/misplacement-decision` | GET 로그인, PUT 사서 (REVIEW 회차의 오배치 관측 조치: `RELOCATED`·`FALSE_DETECTION`·`HOLD`, 메모. 기록만 하고 도서 위치는 회차 확정 때 반영, 응답의 `effective` 로 유효 여부) |
| GET | `/api/scan-sessions/{id}/misplacement-decisions` | 로그인 (회차의 오배치 조치 목록, 무효 포함, `shelfId` 선택) |
| GET | `/api/scan-sessions/{id}/action-summary` | 로그인 (1차 조치 현황: 검토 필요·오배치 전체/완료/미처리, 확정 가능 여부) |
| GET | `/api/scan-sessions/{id}/books/{bookId}/evaluation` | 로그인 (도서 평가 상세: 종합 결과·선정 근거·평가축별 JEV/Backend 결과, 평가에 쓴 기준 점수(`composite.threshold`)와 평가축별 점수·가중치·기여도·근거(`contributions`), 최근 대출·복본 수(`facts`)) |

## 프로젝트 구조
```
src/main/java/com/__found/smart_library/
├── domain/    # 도메인별 패키지 (controller / service / repository / entity / dto)
└── global/    # 공통 (entity, config, exception, response)
```
- 엔티티는 `BaseEntity` 상속, 성공 응답은 `ApiResponse`, 예외는 `BusinessException` + `ErrorCode` 사용

---

## 브랜치 전략
`main` + 작업 브랜치 구성 (GitHub Flow).

| 브랜치 | 설명 |
| --- | --- |
| `main` | 항상 배포 가능한 안정 버전. 직접 push 금지, PR로만 머지 |
| `feat/{이슈번호}-{설명}` | 기능 개발 (예: `feat/12-book-search`) |
| `fix/{이슈번호}-{설명}` | 버그 수정 |
| `refactor/…`, `docs/…`, `chore/…` | 그 외 작업 |

규칙
- 작업 브랜치는 `main`에서 분기하고, 작업이 끝나면 `main`으로 PR
- PR은 **최소 1명 approve** 후 머지 (Squash and merge 권장)
- 머지된 작업 브랜치는 삭제

## 이슈 컨벤션
- 제목: `[타입] 작업 내용` (예: `[Feat] 도서 검색 API 구현`)
- 타입: `Feat` · `Fix` · `Refactor` · `Docs` · `Chore` · `Test`
- 본문: 작업 개요 / 상세 TODO(체크리스트) / 참고 사항
- 이슈 하나 = 브랜치 하나 = PR 하나를 기본으로 하고, PR에는 `closes #이슈번호`를 적는다.
- 담당자(Assignee)와 라벨을 지정한다.

## 커밋 메시지 컨벤션
```
타입: 제목 (50자 이내, 마침표 없음)

본문 (선택) - 무엇을, 왜 변경했는지
```

| 타입 | 설명 |
| --- | --- |
| `feat` | 새로운 기능 |
| `fix` | 버그 수정 |
| `refactor` | 동작 변화 없는 코드 개선 |
| `docs` | 문서 수정 |
| `test` | 테스트 추가/수정 |
| `chore` | 빌드, 설정, 의존성 등 기타 |
| `style` | 포맷팅 등 코드 의미 없는 변경 |

예) `feat: 도서 검색 API 추가`, `fix: 대출 연장 시 NPE 수정`

## PR 컨벤션
- 제목은 커밋 컨벤션과 동일 (`feat: 도서 검색 API 추가`)
- `.github/pull_request_template.md` 양식에 맞춰 작성
- 리뷰는 되도록 하루 안에, 코멘트는 반영 후 resolve

## 서가 촬영 결과 수신

`POST /api/vision/observations`는 기존 JSON과 한 서가의 사진 한 장을 포함한 `multipart/form-data`를 받는다. 두 형식 모두 `X-Vision-Api-Key`가 필요하고 장비 촬영은 `X-Capture-Token`도 필요하다.

- `image`는 JPEG 원본이다. 최대 16 MiB, 1,600만 픽셀이다.
- `result`는 `application/json` 형식으로 기존 관측마다 `bbox`를 추가한다. 예를 들어 `[10, 0, 70, 100]`은 왼쪽 위 (10, 0)에서 오른쪽 아래 (70, 100) 직전까지의 픽셀 영역이다.
- 같은 관측의 선택 필드 `polygon`은 원본 JPEG 좌상단 기준 픽셀을 순서대로 나열한 배열이다. 예를 들어 `[[12, 1], [65, 3], [69, 97], [14, 99]]`처럼 정수 좌표 3~512개를 보내며 마지막 점에서 첫 점으로 자동으로 연결한다. 각 점은 이미지 안에 있어야 하며 윤곽의 면적이 있고 해당 상자와 겹쳐야 한다. 판정 표시본에는 윤곽을 그리고 윤곽이 없는 관측은 상자를 그린다. 같은 사진을 재전송할 때 윤곽도 동일해야 한다.
- `vision_capture`에 이미지 경로와 관측별 좌표·매칭·판정을 저장한다. `VISION_CAPTURE_DIR` 아래에 회차별로 원본과 판정 표시본을 보관한다. 로컬 기본값은 `./vision-captures`이며 운영 Compose는 별도 `vision-captures` 볼륨을 사용한다. DB 백업 시 사진 볼륨도 따로 보관한다.
- 같은 사진과 결과를 재전송하면 200, 저장된 사진·좌표·관측과 다르면 409를 반환한다. 최초 저장은 201이며 사진 저장에 실패하면 점검 결과도 롤백한다.

### 인식 서버 연결

- `OCR_SERVER_MODE=FARGATE`가 기본값이다. 백엔드가 촬영 대기 시 작업을 시작하고 저장·취소·만료 후 종료한다.
- 상시 실행 중인 서버에는 `OCR_SERVER_MODE=EXTERNAL`, `OCR_SERVER_URL=http://<사설 주소>:8080`을 사용한다. 끝에 슬래시를 붙이지 않는다. 백엔드는 ECS를 제어하지 않으며 두 모드 모두 `GET /ready`에서 204를 확인한 뒤 장비에 촬영을 허용한다.
- Nginx가 장비의 `/ocr/scan/complete-session`을 같은 서버의 `/scan/complete-session`으로 전달한다. 모드를 바꿀 때는 활성 촬영이 없는 상태에서 URL과 모드를 함께 변경하고 백엔드와 Nginx를 재생성한다. Fargate로 복귀할 때는 URL을 기본값으로 되돌린다.

### 서가 목록 기반 식별

1. 인식 서버는 `GET /api/vision/catalog?scanSessionId=7&shelfCode=A-01`에 서버 키와 해당 촬영 토큰을 보낸다. 수령한 촬영 작업의 대상 서가에서 대출·분실·제적 도서를 제외한 정상 배치 목록과 `catalogVersion`을 받는다. 이미 저장된 사진이면 목록 대신 `savedHash`로 원본 SHA-256을 대조한다.
2. 목록을 사용한 사진은 `result` 최상단에 `catalogVersion`을 넣고 각 관측에 `ocrText`, `bbox`, `candidateRefs`를 보낸다. 후보는 목록에 포함된 `ref`의 배열이며 빈 배열이면 미식별, 한 개면 식별, 두세 개면 사서가 검토한다. 촬영 중 목록이 변경되면 409를 반환한다.
3. 기존 OCR 원문으로 식별할 때는 버전과 후보 필드를 모두 생략한다. 두 경로에 동일한 중복 및 서가 순서 판정을 적용한다.
