# 서가 한 컷 점검

사서가 기존 웹 점검 화면에서 회차를 만들면 Spring이 해당 자료실의 활성 서가 중 `DEVICE_CAPTURE_SHELF_CODE`와 코드가 일치하는 서가에 촬영 작업 하나를 등록한다. 설정한 서가가 없는 자료실은 기존 회차만 생성한다. 한 컷에 해당 서가의 책들이 들어오도록 기기의 위치를 먼저 잡는다. 자료실에 이미 진행 중이거나 검토 중인 회차가 있으면 기존 회차 생성 규칙이 적용된다.

## 실행 순서

1. 안드로이드 앱에서 **자동 촬영 대기 → 카메라 켜고 대기**를 선택한다. 앱을 화면에 열어 둔다.
2. 웹이 기존 사서용 `POST /api/scan-sessions`로 회차 이름과 자료실을 보낸다.
3. Spring이 회차와 촬영 작업을 한 트랜잭션으로 저장한다. 5초 주기의 작업이 전용 ECS 서비스의 목표 태스크 수를 1로 맞춘다. 태스크가 실행 중이고 사설 OCR 서버의 `GET /ready`가 204를 반환하면 촬영을 허용한다. Python은 모델이 로드되고 Spring 전송 설정이 있을 때 준비 신호를 반환한다.
4. 앱이 3초마다 `POST /api/device-capture/claim`을 보낸다. 장비 키와 설치별 UUID는 각각 `X-Device-Key`, `X-Device-Id` 헤더로 보낸다. 대기 중이면 204, 촬영 가능하면 200과 `sessionId`, `shelfCode`, 회차 전용 `uploadToken`을 받는다. 먼저 수신한 기기만 같은 명령을 다시 받을 수 있다.
5. 앱이 한 번 찍은 JPEG를 `POST /ocr/scan/complete-session?scanSessionId=…&shelfCode=…`에 보낸다. OCR 서버는 왼쪽부터 읽은 결과와 `X-Capture-Token`을 기존 Vision 수신 API로 전달한다. Spring은 촬영한 서가에 관측을 저장하고 해당 서가를 `RESULT_RECEIVED`로 바꾼다. 앱은 HTTP 204를 받는다. 자동 촬영 회차의 점검 대상은 설정한 서가 한 곳이다. 결과가 저장되면 회차는 `REVIEW`가 되고 웹의 서가 탭에서 해당 서가의 결과를 볼 수 있다.
6. Spring이 촬영 대상 서가의 저장 상태를 읽고 ECS 서비스의 목표 태스크 수를 0으로 되돌린다. 실행 및 대기 태스크가 모두 0이 되면 장비 작업을 완료 처리한다. 같은 사진의 재전송에는 기존 저장 결과를 사용한다.

사서는 `GET /api/device-capture/jobs/{sessionId}`로 진행 상태를 확인할 수 있다. 15분 안에 결과가 들어오지 않거나 회차를 삭제하면 Spring이 태스크를 종료한다. 시간 초과 회차는 점검 결과 없이 `IN_PROGRESS`에 남는다. 새로 촬영하려면 해당 회차를 삭제하고 다시 시작한다. Spring이 재시작되면 DB에 남은 작업에서 이어서 ECS 상태를 맞춘다.

## 운영 연결 설정

| 구성 요소 | 설정 |
| --- | --- |
| Spring 컨테이너 | `DEVICE_CAPTURE_ENABLED=true`, 32자 이상의 `DEVICE_CAPTURE_KEY`, 실제 촬영 위치의 `DEVICE_CAPTURE_SHELF_CODE` (예: `E-01`), `AWS_REGION=ap-southeast-2` |
| EC2 인스턴스 역할 | Spring 컨테이너가 역할 자격 증명을 사용할 수 있어야 한다. 대상 ECS 서비스에 `ecs:DescribeServices`, `ecs:UpdateService` 권한을 준다. |
| ECS | 클러스터·서비스의 기본 이름은 모두 `shelf-ocr`다. 서비스는 초기 목표 0으로 두고 이 점검용으로 사용한다. |
| OCR | `/ready`와 회차 토큰 전달이 포함된 이미지가 필요하다. 기존 `SPRING_OCR_URL`과 `VISION_API_KEY`를 설정한다. Spring에서 `http://shelf-ocr.libsync.internal:8080/ready`에 접근할 수 있어야 한다. |
| 웹 | `VITE_API_MODE=http`와 Spring 기본 주소를 설정한다. |
| 기기 | Spring 기본 주소, OCR 기본 주소, Spring과 같은 장비 키를 입력한다. 운영 기본 주소는 각각 `https://api.libsync.cloud`, `https://api.libsync.cloud/ocr`다. |

로컬에서는 Spring 환경변수 `DEVICE_CAPTURE_PROBE`로 로컬 OCR의 준비 주소를 지정할 수 있다. `DEVICE_CAPTURE_CLUSTER`, `DEVICE_CAPTURE_SERVICE`는 기본 ECS 이름을 바꿀 때 쓴다. 휴대폰을 USB로 시험할 때에는 `adb reverse`로 Spring과 OCR 포트를 각각 연결한다. 실제 AWS 권한과 과금 없이 제어 흐름만 검증하려면 ECS 클라이언트가 루프백 테스트 서버를 바라보도록 `AWS_ENDPOINT_URL_ECS`를 설정한다.
