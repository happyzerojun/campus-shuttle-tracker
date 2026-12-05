# 조선대 셔틀버스 실시간 위치

조선대학교 교내 셔틀버스의 현재 위치와 정류장 도착 예상 시간을 학생이 지도에서 확인하는 웹 서비스(MVP). 모든 화면과 문구는 한국어.

## Run & Operate

- 워크플로 `artifacts/shuttle: web` — 셔틀 서비스 개발 서버 (Spring Boot, `mvn spring-boot:run`)
- `pnpm --filter @workspace/shuttle run test` — 단위 + 통합 테스트 (Maven, 약 1분). 통합 테스트는 내장 PostgreSQL의 `shuttle_test` 스키마를 매번 새로 만들어 쓴다
- `artifacts/shuttle/load-test/run.sh <이름>` — k6 부하 테스트(개발 서버 대상). 끝나면 `cleanup.sh`로 시험용 데이터 삭제
- `pnpm --filter @workspace/shuttle run db:apply` — `artifacts/shuttle/db/schema.sql`을 개발 DB에 적용 (멱등)
- `pnpm --filter @workspace/shuttle run build` — `target/shuttle.jar` 생성
- 필수 환경 변수: `ADMIN_PIN`, `SESSION_SECRET`, `PG*` (없으면 기동 실패). 선택: `SEED_DEMO_DATA`, `DEMO_DRIVER_PIN`
- Java 코드 수정 후에는 워크플로를 다시 시작해야 반영된다. 템플릿·정적 파일도 클래스패스에서 읽으므로 마찬가지.

## Stack

- 셔틀 서비스: Java 21, Spring Boot 3.5, Spring Data JPA, PostgreSQL(Replit 내장), WebSocket(STOMP), Thymeleaf, Leaflet + OpenStreetMap, 바닐라 JS
- 이 스택은 사용자가 지정한 것이다. React/Node로 바꾸지 않는다.
- 프로젝트 틀: pnpm 워크스페이스. `artifacts/api-server`(Express)와 `lib/*`는 템플릿 기본 구성이며 셔틀 서비스는 쓰지 않는다.

## Where things live

- `artifacts/shuttle/README.md` — 설계 결정, 트래픽 병목과 대응안, 알려진 한계 (한국어)
- `artifacts/shuttle/db/schema.sql` — DB 스키마 원본
- `artifacts/shuttle/src/main/resources/application.yml` — 설정값 (전송 주기, 신호 끊김 기준, 통계 기준 등)
- `artifacts/shuttle/src/main/java/kr/chosun/shuttle/` — `location`(위치 수신·최신 위치·이력 버퍼·도착 예상), `geo`(경로 투영), `trip`, `stats`, `simulator`, `auth`, `web`(컨트롤러)
- `artifacts/shuttle/src/main/resources/templates`, `static` — 화면 (학생 `/`, 기사 `/driver`, 관리자 `/admin`)
- `artifacts/shuttle/src/main/resources/seed/` — 시연용 노선 경로

## Architecture decisions

- 최신 위치(`bus_location_latest`, 버스당 1행 upsert)와 이력(`location_history`, 배치 INSERT)을 분리. upsert는 `recorded_at`이 더 최신일 때만 갱신.
- 같은 버스의 열린 운행은 부분 유니크 인덱스(`uq_trip_one_open_per_bus`)로 DB가 막는다.
- 기사 → 서버는 HTTP POST, 서버 → 학생만 STOMP. 클라이언트의 STOMP SEND는 전부 버린다.
- 위치 방송은 받는 즉시가 아니라 1초마다 버스당 최신 1건을 묶어 `LOCATIONS` 메시지로 보낸다(부하 테스트에서 방송량이 먼저 한계에 닿음).
- "신호 끊김"은 서버 수신 시각 기준 30초. 순서 판단은 기기 측정 시각 기준.
- 스키마는 `db/schema.sql`이 원본이고 JPA는 `ddl-auto: validate`만 한다.
- Express API 서버가 `/api`를 쓰므로 셔틀 API는 `/v1`, 웹소켓은 `/ws`.

## Product

- 학생: 지도에서 움직이는 셔틀, 정류장별 도착 예상 시간, 신호 끊김 표시
- 기사: 차량 PIN 로그인, 운행 시작/종료, 5초마다 위치 전송
- 관리자: 노선·정류장·차량 등록, 날짜별 운행 기록, 정류장별 평균 대기시간, 시뮬레이터 on/off

## User preferences

- 지정한 기술 스택을 반드시 지킨다.
- 공개 배포(Publish)는 하지 않는다. 개발 미리보기에서 시뮬레이터로 확인하는 데까지만.
- 좌표는 근사치여도 된다.

## Gotchas

- `pnpm --filter @workspace/db run push`(Drizzle push)를 실행하지 않는다. `lib/db` 스키마가 비어 있어 셔틀 테이블을 지우려고 한다. 스키마 변경은 `db/schema.sql`을 고치고 `db:apply`로 적용한다.
- `application.yml`에서 필수 환경 변수는 `${VAR:}`처럼 빈 기본값을 두고 `AppProperties` 검증으로 막는다. `${VAR}`로 쓰면 변수가 없을 때 그 글자가 그대로 값이 된다.
- 개발 환경의 `ADMIN_PIN`, `DEMO_DRIVER_PIN`은 시연용 일반 환경 변수다. 공개 배포 전에 `ADMIN_PIN`을 Secret으로 새로 넣는다.
- 시뮬레이터 상태는 메모리에 있어 서버를 다시 시작하면 꺼진다.
- Testcontainers는 이 환경에서 쓰지 않는다(Ryuk 기동 실패, 끄면 테스트 프로세스가 강제 종료됨). 이유는 README "테스트".

## Pointers

- See the `pnpm-workspace` skill for workspace structure, TypeScript setup, and package details
