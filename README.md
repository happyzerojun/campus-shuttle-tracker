<div align="center">
  <h1>🚌 조선대 셔틀버스 실시간 위치 (MVP)</h1>
  <p><a href="https://github.com/happyzerojun/campus-shuttle-tracker/actions/workflows/ci.yml"><img src="https://github.com/happyzerojun/campus-shuttle-tracker/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a></p>
  <p><strong>교내 셔틀버스가 지금 어디 있는지 학생이 지도에서 확인하는 웹 서비스</strong></p>
  <p>2026년 5월에 작성한 파일럿 제안을 실제로 동작하는 MVP로 만들었어요.</p>
  <p>🧪 <b>테스트</b> 22개 (단위 17 · 실제 서버와 PostgreSQL을 띄우는 통합 5) &nbsp;·&nbsp; 📈 <b>k6 부하 테스트</b> 개선 전후 비교</p>
</div>

실제 앱 코드는 [`artifacts/shuttle`](artifacts/shuttle)에 있고, 설계 결정 9개·병목 분석·부하 테스트 전체 표·한계는 [앱 README](artifacts/shuttle/README.md)에 정리했어요. 루트의 `lib`, `scripts`, `artifacts/api-server`, `artifacts/mockup-sandbox`는 Replit 작업 공간 템플릿이 만든 폴더예요.

## 🎯 한눈에 보기

| 문제 | 해결 | 증거 |
|---|---|---|
| 모바일 네트워크에서 **늦게 온 옛 위치가 최신 위치를 덮는다** | `ON CONFLICT ... DO UPDATE ... WHERE latest.recorded_at < EXCLUDED.recorded_at` 한 문장으로 비교와 쓰기 | 통합 테스트 "늦게 온 위치 무시" 통과 |
| 운행 시작 버튼을 여러 번 누르면 **열린 운행이 둘** 생긴다 | 부분 유니크 인덱스 `ON trip (bus_id) WHERE ended_at IS NULL`, 위반은 409로 변환 | 운행 시작 10건 동시 요청 → 열린 운행 1개 |
| 위치를 받는 즉시 방송하면 **메시지가 `수신 횟수 × 접속자 수`로 폭증** | 1초마다 버스당 최신 1건만 묶어 한 메시지로 방송 | 50배 부하에서 학생 화면 지연 p95 **10,520ms → 1,143ms** |
| 기기 시계가 틀리면 **순서·끊김 판단이 망가진다** | 순서는 기기 측정 시각, 끊김은 서버 수신 시각. 10초 넘게 미래인 위치는 거부 | 통합 테스트 "미래 시각 위치 거부" 통과 |
| 이력 INSERT가 **위치 1건마다 커밋 1번** | 최신 위치(버스당 1행 upsert)와 이력(메모리 버퍼 → 5초마다 배치 INSERT) 분리 | 50배 부하에서 위치 전송 p95 23.7ms |

## 💻 Tech Stack

| 구분 | 기술 |
|---|---|
| **Backend** | ![Java 21](https://img.shields.io/badge/Java_21-007396?style=flat&logo=openjdk&logoColor=white) ![Spring Boot 3.5](https://img.shields.io/badge/Spring_Boot_3.5-6DB33F?style=flat&logo=springboot&logoColor=white) ![Spring Data JPA](https://img.shields.io/badge/Spring_Data_JPA-6DB33F?style=flat&logo=spring&logoColor=white) ![Maven](https://img.shields.io/badge/Maven-C71A36?style=flat&logo=apachemaven&logoColor=white) |
| **Database** | ![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?style=flat&logo=postgresql&logoColor=white) |
| **Realtime** | ![WebSocket + STOMP](https://img.shields.io/badge/WebSocket_+_STOMP-010101?style=flat&logo=socketdotio&logoColor=white) |
| **Frontend** | ![Thymeleaf](https://img.shields.io/badge/Thymeleaf-005F0F?style=flat&logo=thymeleaf&logoColor=white) ![Leaflet](https://img.shields.io/badge/Leaflet-199900?style=flat&logo=leaflet&logoColor=white) ![OpenStreetMap](https://img.shields.io/badge/OpenStreetMap-7EBC6F?style=flat&logo=openstreetmap&logoColor=white) |
| **Test** | ![JUnit5](https://img.shields.io/badge/JUnit5-25A162?style=flat&logo=junit5&logoColor=white) ![k6](https://img.shields.io/badge/k6-7D64FF?style=flat&logo=k6&logoColor=white) ![GitHub Actions](https://img.shields.io/badge/GitHub_Actions-2088FF?style=flat&logo=githubactions&logoColor=white) |

## 🏗 Architecture

```
기사 휴대폰 ──HTTP POST /v1/driver/locations──┐
시뮬레이터 ──(같은 메서드 호출)────────────────┤
                                              ▼
                                   LocationIngestService
                                    │        │        │
              bus_location_latest ◀─┘        │        └─▶ LiveBroadcaster ─(1초마다 묶어서)─▶ STOMP /topic/buses ─▶ 학생 화면
              (버스당 1행, 즉시 upsert)       ▼
                                   LocationHistoryBuffer ─(5초마다 배치 INSERT)─▶ location_history
```

| 화면 | 하는 일 |
|---|---|
| **학생** `/` | 지도에서 운행 중인 셔틀이 움직이고, 정류장을 누르면 노선 경로 기준 남은 거리와 최근 속도로 계산한 도착 예상 시간이 나와요. 30초 동안 위치가 오지 않으면 "신호 끊김"으로 바뀌어요. |
| **기사** `/driver` | 차량 PIN으로 로그인해 운행을 시작·종료하고, 휴대폰 위치를 5초마다 보내요. |
| **관리자** `/admin` | 노선·정류장·차량 관리, 날짜별 운행 기록, 정류장별 평균 대기시간, 시뮬레이터. |

## 📈 부하 테스트 (k6)

명세 부하(버스 20대·5초 주기, 학생 300명)에서는 에러 0%, 위치 전송 p95 30ms 이내로 병목이 없었어요. 어디가 먼저 무너지는지 보려고 위치 전송을 50배(초당 약 200건)로 올렸어요.

| 50배 부하, 학생 300명 | 개선 전 | 개선 후 |
| --- | ---: | ---: |
| 위치 전송 응답 p95 | 40.8ms | 23.7ms |
| 학생 화면 전달 지연 p95 | 10,520ms | 1,143ms |
| 학생에게 보낸 웹소켓 메시지 | 33,145건/초 | 971건/초 |
| 에러율 | 0% | 0% |

- **병목**: 위치를 받는 즉시 방송해 메시지 수가 `위치 수신 횟수 × 접속자 수`로 늘었고, 그 반복을 기사 요청 스레드가 직접 돌려 위치 전송까지 느려졌어요. 위치 수신 경로(인증·upsert·이력 버퍼)와 커넥션 풀은 병목이 아니었어요.
- **개선**: 1초마다 버스당 최신 1건을 묶어 한 메시지로 방송해요. 대가로 명세 부하에서는 화면 반영이 최대 약 1초 늦어져요. 위치가 5초마다 오는 데이터라 받아들였어요.
- **한계**: k6와 서버가 같은 머신이고, 각 수치는 40~60초 1회 실행이에요. 개선 전의 10초 지연은 서버보다 k6 수신 쪽 한계였을 가능성이 커요. 자세한 해석은 앱 README의 "이 수치의 한계"에 있어요.

## ✅ 테스트

단위 테스트 17개, 통합 테스트 5개예요. 통합 테스트는 서버를 실제로 띄워 HTTP·웹소켓으로 호출하고 DB까지 확인해요(기사 로그인 → 운행 시작 → 위치 전송 → 학생 조회, 늦게 온 위치 무시, 운행 시작 10건 동시 요청 시 열린 운행 1개, 미래 시각 위치 거부, 인증 거부). PostgreSQL 안에 테스트 전용 스키마를 매번 새로 만들어 써요. GitHub Actions에서는 PostgreSQL 16 서비스 컨테이너로 돌려요.

## ✨ 화면

**▶ 내레이션 시연 영상 (61초, 목소리·배경음 포함)**

https://github.com/user-attachments/assets/03a085dc-3389-430a-9bf7-72e42def1175

<sub>재생이 안 되면 [영상 파일](docs/demo/narrated.mp4)을 열어 주세요.</sub>

**GIF** (가상 셔틀 2대를 시뮬레이터로 돌린 화면)

![캠퍼스 셔틀 시연](docs/demo/demo.gif)

## 🚀 실행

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

- 부하 테스트: `load-test/run.sh <이름>`
