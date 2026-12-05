# 조선대 셔틀버스 실시간 위치 (MVP)

조선대학교 교내 셔틀버스가 지금 어디 있는지 학생이 지도에서 확인하는 웹 서비스입니다. 2026년 5월에 작성한 파일럿 제안을 실제로 동작하는 MVP로 만들었습니다.

실제 앱 코드는 [`artifacts/shuttle`](artifacts/shuttle)에 있고, 설계 결정·부하 테스트 전체 표·한계는 [앱 README](artifacts/shuttle/README.md)에 정리했습니다. 루트의 `lib`, `scripts`, `artifacts/api-server`, `artifacts/mockup-sandbox`는 Replit 작업 공간 템플릿이 만든 폴더입니다.

## 화면

- **학생** `/`: 지도에서 운행 중인 셔틀이 움직이고, 정류장을 누르면 노선 경로 기준 남은 거리와 최근 속도로 계산한 도착 예상 시간이 나옵니다. 30초 동안 위치가 오지 않으면 "신호 끊김"으로 바뀝니다.
- **기사** `/driver`: 차량 PIN으로 로그인해 운행을 시작·종료하고, 휴대폰 위치를 5초마다 보냅니다.
- **관리자** `/admin`: 노선·정류장·차량 관리, 날짜별 운행 기록, 정류장별 평균 대기시간, 시뮬레이터.

## 기술 스택

| 구분 | 사용 기술 |
| --- | --- |
| 서버 | Java 21, Spring Boot 3.5, Spring Data JPA |
| DB | PostgreSQL |
| 실시간 | WebSocket + STOMP |
| 화면 | Thymeleaf, Leaflet, OpenStreetMap |
| 테스트 | JUnit, `@SpringBootTest` 통합 테스트, k6 |

## 핵심 설계

- **최신 위치와 이력 분리**: `bus_location_latest`(버스당 1행, 즉시 upsert)와 `location_history`(메모리 버퍼에 모아 5초마다 배치 INSERT). 이력에는 `(bus_id, recorded_at)` UNIQUE 인덱스를 두어 조회 범위를 좁히고 재전송 중복을 `ON CONFLICT DO NOTHING`으로 거릅니다.
- **늦게 온 위치가 최신 위치를 덮지 않음**: `ON CONFLICT ... DO UPDATE ... WHERE latest.recorded_at < EXCLUDED.recorded_at`. 비교와 쓰기가 한 문장이라 동시 요청끼리 경합해도 결과가 뒤집히지 않습니다. 10초 넘게 미래 시각인 위치는 거부합니다.
- **열린 운행은 버스당 하나**: `CREATE UNIQUE INDEX uq_trip_one_open_per_bus ON trip (bus_id) WHERE ended_at IS NULL`. 동시 요청은 DB가 막고 서버는 409로 돌려줍니다.
- **순서와 끊김 판단의 시각을 분리**: 순서는 기기 측정 시각(`recorded_at`), 신호 끊김은 서버 수신 시각(`received_at`)으로 판단합니다.

## 테스트

단위 테스트 17개, 통합 테스트 5개가 통과합니다. 통합 테스트는 서버를 실제로 띄워 HTTP·웹소켓으로 호출하고 DB까지 확인합니다(기사 로그인→운행 시작→위치 전송→학생 조회, 늦게 온 위치 무시, 운행 시작 10건 동시 요청 시 열린 운행 1개, 미래 시각 위치 거부, 인증 거부). 작업 환경에서 Testcontainers가 동작하지 않아 PostgreSQL의 테스트 전용 스키마를 매번 새로 만들어 씁니다.

## 부하 테스트 (k6)

명세 부하(버스 20대·5초 주기, 학생 300명)에서는 에러 0%, 위치 전송 p95 30ms 이내로 병목이 없었습니다. 어디가 먼저 무너지는지 보려고 위치 전송을 50배(초당 약 200건)로 올렸습니다.

| 50배 부하, 학생 300명 | 개선 전 | 개선 후 |
| --- | ---: | ---: |
| 위치 전송 응답 p95 | 40.8ms | 23.7ms |
| 학생 화면 전달 지연 p95 | 10,520ms | 1,143ms |
| 학생에게 보낸 웹소켓 메시지 | 33,145건/초 | 971건/초 |
| 에러율 | 0% | 0% |

- **병목**: 위치를 받는 즉시 방송해 메시지 수가 `위치 수신 횟수 × 접속자 수`로 늘었고, 그 반복을 기사 요청 스레드가 직접 돌려 위치 전송까지 느려졌습니다. 위치 수신 경로(인증·upsert·이력 버퍼)와 커넥션 풀은 병목이 아니었습니다.
- **개선**: 1초마다 버스당 최신 1건을 묶어 한 메시지로 방송합니다. 대가로 명세 부하에서는 화면 반영이 최대 약 1초 늦어집니다. 위치가 5초마다 오는 데이터라 받아들였습니다.
- **한계**: k6와 서버가 같은 머신이고, 각 수치는 40~60초 1회 실행입니다. 개선 전의 10초 지연은 서버보다 k6 수신 쪽 한계였을 가능성이 큽니다. 자세한 해석은 앱 README의 "이 수치의 한계"에 있습니다.

## 로컬 실행

필요한 것: Java 21, Maven, Docker

```bash
cd artifacts/shuttle
docker compose up -d                  # PostgreSQL 16, 처음 뜰 때 db/schema.sql 자동 적용
cp .env.example .env                  # ADMIN_PIN, SESSION_SECRET 두 값만 채우면 됩니다
set -a; source .env; set +a
mvn spring-boot:run
```

- 학생 화면: http://localhost:8080
- 관리자 화면: http://localhost:8080/admin 에서 `.env`에 넣은 `ADMIN_PIN`으로 로그인 → "시뮬레이터" 탭에서 켜면 가상 셔틀 2대가 시연 노선을 돕니다. 실제 버스나 휴대폰 없이 전체 흐름을 볼 수 있습니다.
- 테스트: 같은 터미널에서 `mvn test` (단위 17개, 통합 5개). 통합 테스트는 같은 DB에 `shuttle_test` 스키마를 따로 만들어 씁니다.

환경 변수 설명은 [`.env.example`](artifacts/shuttle/.env.example)에 있습니다. PIN 같은 비밀 값은 저장소에 두지 않습니다.
