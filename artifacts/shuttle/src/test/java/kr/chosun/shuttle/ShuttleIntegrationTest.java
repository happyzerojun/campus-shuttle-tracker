package kr.chosun.shuttle;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Type;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.chosun.shuttle.location.LocationHistoryBuffer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * HTTP와 DB를 실제로 거치는 통합 테스트.
 *
 * <p>Replit 내장 PostgreSQL 안에 테스트 전용 스키마({@value #TEST_SCHEMA})를 매번 새로 만들고, 운영과 같은
 * {@code db/schema.sql}을 적용한 뒤, 실제 포트에 띄운 서버를 HTTP/WebSocket으로 호출한다. 접속 URL의
 * {@code currentSchema}로 검색 경로를 이 스키마 하나로 고정하므로 개발 데이터(public 스키마)는 건드리지 않는다.
 * 부분 유니크 인덱스와 조건부 upsert는 PostgreSQL 고유 동작이라 H2 같은 대체 DB로는 검증할 수 없다.
 * (Testcontainers를 쓰지 않은 이유는 README "테스트" 참고.)
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.admin-pin=" + ShuttleIntegrationTest.ADMIN_PIN,
        "app.token-secret=integration-test-secret-0123456789abcdef",
        "app.seed-demo-data=false",
        "server.servlet.context-path=/" })
class ShuttleIntegrationTest {

    static final String ADMIN_PIN = "135790";
    private static final String DRIVER_PIN = "4826";
    private static final AtomicLong SEQ = new AtomicLong();

    // 정류장 두 곳(약 290m 떨어짐)과 그 사이의 두 지점
    private static final double[] STOP_A = {35.1400, 126.9300};
    private static final double[] STOP_B = {35.1420, 126.9320};
    private static final double[] NEAR_A = {35.1402, 126.9302};
    private static final double[] MIDWAY = {35.1410, 126.9310};

    static final String TEST_SCHEMA = "shuttle_test";

    /** 스프링 컨텍스트가 뜨기 전에(JPA 스키마 검증 전에) 테스트 스키마를 새로 만들고 접속 정보를 바꿔 끼운다. */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        String url = "jdbc:postgresql://" + env("PGHOST") + ":" + env("PGPORT") + "/" + env("PGDATABASE")
                + "?currentSchema=" + TEST_SCHEMA + "&reWriteBatchedInserts=true&ApplicationName=chosun-shuttle-test";
        try (Connection connection = DriverManager.getConnection(url, env("PGUSER"), env("PGPASSWORD"))) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + TEST_SCHEMA + " CASCADE");
                statement.execute("CREATE SCHEMA " + TEST_SCHEMA);
            }
            // 메이븐은 모듈 디렉터리(artifacts/shuttle)에서 테스트를 실행한다.
            ScriptUtils.executeSqlScript(connection, new FileSystemResource("db/schema.sql"));
        }
        registry.add("spring.datasource.url", () -> url);
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("통합 테스트에는 환경 변수 " + name + " 가 필요합니다(Replit 내장 PostgreSQL 접속 정보)");
        }
        return value;
    }

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private LocationHistoryBuffer historyBuffer;
    @Autowired
    private ObjectMapper json;

    /** 설정이 잘못돼 개발 데이터가 있는 스키마에 붙었다면 아무것도 쓰기 전에 멈춘다. */
    @BeforeEach
    void 테스트_전용_스키마에_연결돼_있다() {
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo(TEST_SCHEMA);
    }

    @Test
    void 기사가_로그인해_운행을_시작하고_위치를_보내면_학생_화면_조회와_웹소켓에_나타난다() throws Exception {
        Fixture f = newBusOnRoute();

        ResponseEntity<JsonNode> wrongPin = call(HttpMethod.POST, "/v1/driver/login", null,
                Map.of("busId", f.busId(), "pin", "0000"));
        assertThat(wrongPin.getStatusCode().value()).isEqualTo(401);

        String token = driverLogin(f.busId());
        ResponseEntity<JsonNode> beforeTrip = sendLocation(token, NEAR_A, System.currentTimeMillis());
        assertThat(beforeTrip.getStatusCode().value()).as("운행 시작 전 위치 전송").isEqualTo(409);

        ResponseEntity<JsonNode> started = call(HttpMethod.POST, "/v1/driver/trips", token,
                Map.of("routeId", f.routeId()));
        assertThat(started.getStatusCode().value()).isEqualTo(200);
        long tripId = started.getBody().get("tripId").asLong();

        BlockingQueue<JsonNode> events = subscribeToLiveTopic();
        long recordedAt = System.currentTimeMillis();
        ResponseEntity<JsonNode> sent = sendLocation(token, MIDWAY, recordedAt);
        assertThat(sent.getStatusCode().value()).isEqualTo(200);
        assertThat(sent.getBody().get("accepted").asInt()).isEqualTo(1);

        // 학생 화면 첫 로딩(REST 스냅샷)
        JsonNode bus = liveBus(f.busId());
        assertThat(bus).as("/v1/live 에 운행 중인 버스가 보여야 한다").isNotNull();
        assertThat(bus.get("tripId").asLong()).isEqualTo(tripId);
        assertThat(bus.get("lat").asDouble()).isEqualTo(MIDWAY[0]);
        assertThat(bus.get("lng").asDouble()).isEqualTo(MIDWAY[1]);
        assertThat(bus.get("recordedAtMs").asLong()).isEqualTo(recordedAt);
        assertThat(bus.get("offsetM").asDouble()).as("노선 위 진행 거리").isBetween(100.0, 200.0);

        // 학생 화면 실시간 갱신(WebSocket)
        JsonNode pushed = awaitLocationOf(events, f.busId());
        assertThat(pushed).as("웹소켓으로 위치가 전달돼야 한다").isNotNull();
        assertThat(pushed.get("lat").asDouble()).isEqualTo(MIDWAY[0]);

        // 이력은 버퍼를 거쳐 배치로 저장된다
        historyBuffer.flush();
        assertThat(count("SELECT count(*) FROM location_history WHERE bus_id = ? AND trip_id = ?", f.busId(), tripId))
                .isEqualTo(1);

        assertThat(call(HttpMethod.POST, "/v1/driver/trips/current/end", token, null).getStatusCode().value())
                .isEqualTo(200);
        assertThat(liveBus(f.busId())).as("운행을 끝낸 버스는 학생 화면에서 사라진다").isNull();
        assertThat(sendLocation(token, MIDWAY, System.currentTimeMillis()).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void 늦게_도착한_오래된_위치는_최신_위치를_덮어쓰지_않고_이력에만_남는다() {
        Fixture f = newBusOnRoute();
        String token = startTrip(f);
        long now = System.currentTimeMillis();

        assertThat(sendLocation(token, MIDWAY, now).getBody().get("accepted").asInt()).isEqualTo(1);
        // 20초 전에 측정됐지만 네트워크 사정으로 뒤늦게 도착한 위치
        ResponseEntity<JsonNode> late = sendLocation(token, NEAR_A, now - 20_000);
        assertThat(late.getStatusCode().value()).isEqualTo(200);
        // 응답을 못 받은 기사 폰이 같은 위치를 다시 보낸 경우
        assertThat(sendLocation(token, MIDWAY, now).getStatusCode().value()).isEqualTo(200);

        Map<String, Object> latest = jdbc.queryForMap(
                "SELECT lat, lng, (extract(epoch FROM recorded_at) * 1000)::bigint AS recorded_ms "
                        + "FROM bus_location_latest WHERE bus_id = ?", f.busId());
        assertThat(latest.get("lat")).isEqualTo(MIDWAY[0]);
        assertThat(latest.get("lng")).isEqualTo(MIDWAY[1]);
        assertThat(latest.get("recorded_ms")).isEqualTo(now);

        JsonNode bus = liveBus(f.busId());
        assertThat(bus.get("lat").asDouble()).isEqualTo(MIDWAY[0]);
        assertThat(bus.get("recordedAtMs").asLong()).isEqualTo(now);

        historyBuffer.flush();
        assertThat(count("SELECT count(*) FROM location_history WHERE bus_id = ?", f.busId()))
                .as("오래된 위치도 이력에는 남고, 중복 재전송은 한 번만 저장된다").isEqualTo(2);
    }

    @Test
    void 같은_버스에_운행_시작을_동시에_10번_보내도_열린_운행은_하나뿐이다() throws Exception {
        Fixture f = newBusOnRoute();
        String token = driverLogin(f.busId());
        int requests = 10;

        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CyclicBarrier startTogether = new CyclicBarrier(requests);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            results.add(pool.submit(() -> {
                startTogether.await(10, TimeUnit.SECONDS);
                return call(HttpMethod.POST, "/v1/driver/trips", token, Map.of("routeId", f.routeId()))
                        .getStatusCode().value();
            }));
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> result : results) {
            statuses.add(result.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertThat(statuses).filteredOn(s -> s == 200).as("성공한 요청: %s", statuses).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).as("거절된 요청: %s", statuses).hasSize(requests - 1);
        assertThat(count("SELECT count(*) FROM trip WHERE bus_id = ? AND ended_at IS NULL", f.busId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM trip WHERE bus_id = ?", f.busId())).isEqualTo(1);
    }

    @Test
    void 미래_시각의_위치는_거부하고_이후의_정상_위치는_그대로_받는다() {
        Fixture f = newBusOnRoute();
        String token = startTrip(f);

        ResponseEntity<JsonNode> future = sendLocation(token, NEAR_A, System.currentTimeMillis() + 60_000);
        assertThat(future.getStatusCode().value()).isEqualTo(200);
        assertThat(future.getBody().get("accepted").asInt()).isZero();
        assertThat(future.getBody().get("rejected").asInt()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM bus_location_latest WHERE bus_id = ?", f.busId())).isZero();
        assertThat(liveBus(f.busId()).get("lat").isNull()).as("거부된 위치는 학생 화면에 나오지 않는다").isTrue();

        // 시계가 틀린 한 건이 이후의 정상 위치를 "더 오래된 것"으로 만들어서는 안 된다.
        long now = System.currentTimeMillis();
        assertThat(sendLocation(token, MIDWAY, now).getBody().get("accepted").asInt()).isEqualTo(1);
        assertThat(liveBus(f.busId()).get("recordedAtMs").asLong()).isEqualTo(now);

        historyBuffer.flush();
        assertThat(count("SELECT count(*) FROM location_history WHERE bus_id = ?", f.busId())).isEqualTo(1);
    }

    @Test
    void 토큰이_없거나_역할이_다르면_기사와_관리자_API를_쓸_수_없다() {
        Fixture f = newBusOnRoute();
        String driverToken = driverLogin(f.busId());

        assertThat(call(HttpMethod.POST, "/v1/driver/trips", null, Map.of("routeId", f.routeId()))
                .getStatusCode().value()).isEqualTo(401);
        assertThat(call(HttpMethod.GET, "/v1/admin/buses", null, null).getStatusCode().value()).isEqualTo(401);
        assertThat(call(HttpMethod.GET, "/v1/admin/buses", driverToken, null).getStatusCode().value()).isEqualTo(401);
        assertThat(call(HttpMethod.POST, "/v1/admin/login", null, Map.of("pin", "000000")).getStatusCode().value())
                .isEqualTo(401);
    }

    // ---- 도우미 ----

    private record Fixture(long routeId, long busId) {
    }

    /**
     * 테스트마다 새 노선(정류장 2곳)과 새 차량을 관리자 API로 만든다.
     * 순환 노선으로 두면 A→B→A가 같은 길을 왕복해 중간 지점이 가는 길인지 오는 길인지 모호하므로 편도로 만든다.
     */
    private Fixture newBusOnRoute() {
        String admin = call(HttpMethod.POST, "/v1/admin/login", null, Map.of("pin", ADMIN_PIN))
                .getBody().get("token").asText();
        long n = SEQ.incrementAndGet();
        long routeId = created(call(HttpMethod.POST, "/v1/admin/routes", admin,
                Map.of("name", "테스트 노선 " + n, "color", "#0B4DA2", "circular", false)));
        created(call(HttpMethod.POST, "/v1/admin/routes/" + routeId + "/stops", admin,
                Map.of("name", "A", "lat", STOP_A[0], "lng", STOP_A[1])));
        created(call(HttpMethod.POST, "/v1/admin/routes/" + routeId + "/stops", admin,
                Map.of("name", "B", "lat", STOP_B[0], "lng", STOP_B[1])));
        long busId = created(call(HttpMethod.POST, "/v1/admin/buses", admin,
                Map.of("name", "테스트 셔틀 " + n, "pin", DRIVER_PIN)));
        return new Fixture(routeId, busId);
    }

    private static long created(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode().value()).as("등록 응답: %s", response.getBody()).isEqualTo(200);
        return response.getBody().get("id").asLong();
    }

    private String driverLogin(long busId) {
        ResponseEntity<JsonNode> login = call(HttpMethod.POST, "/v1/driver/login", null,
                Map.of("busId", busId, "pin", DRIVER_PIN));
        assertThat(login.getStatusCode().value()).isEqualTo(200);
        return login.getBody().get("token").asText();
    }

    private String startTrip(Fixture f) {
        String token = driverLogin(f.busId());
        assertThat(call(HttpMethod.POST, "/v1/driver/trips", token, Map.of("routeId", f.routeId()))
                .getStatusCode().value()).isEqualTo(200);
        return token;
    }

    private ResponseEntity<JsonNode> sendLocation(String token, double[] at, long recordedAtMs) {
        return call(HttpMethod.POST, "/v1/driver/locations", token,
                Map.of("points", List.of(Map.of("lat", at[0], "lng", at[1], "recordedAtMs", recordedAtMs))));
    }

    /** 학생 화면이 쓰는 공개 스냅샷에서 해당 버스를 찾는다. 없으면 null. */
    private JsonNode liveBus(long busId) {
        ResponseEntity<JsonNode> live = call(HttpMethod.GET, "/v1/live", null, null);
        assertThat(live.getStatusCode().value()).isEqualTo(200);
        for (JsonNode bus : live.getBody().get("buses")) {
            if (bus.get("busId").asLong() == busId) {
                return bus;
            }
        }
        return null;
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /** 학생 화면처럼 /topic/buses 를 구독하고, 받은 메시지를 큐에 쌓는다. */
    private BlockingQueue<JsonNode> subscribeToLiveTopic() throws Exception {
        BlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        StompSession session = stomp
                .connectAsync("ws://localhost:" + port + "/ws", new StompSessionHandlerAdapter() {
                })
                .get(5, TimeUnit.SECONDS);
        session.subscribe("/topic/buses", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                try {
                    events.add(json.readTree(new String((byte[]) payload, StandardCharsets.UTF_8)));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        // SUBSCRIBE 프레임이 서버에 등록될 시간을 준다(단순 브로커는 RECEIPT를 보내지 않는다).
        Thread.sleep(500);
        return events;
    }

    /** 해당 버스의 위치가 담긴 메시지를 기다려, 그 버스 정보를 돌려준다. 5초 안에 없으면 null. */
    private static JsonNode awaitLocationOf(BlockingQueue<JsonNode> events, long busId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            JsonNode event = events.poll(200, TimeUnit.MILLISECONDS);
            if (event == null) {
                continue;
            }
            List<JsonNode> buses = new ArrayList<>();
            if (event.hasNonNull("bus")) {
                buses.add(event.get("bus"));
            }
            if (event.hasNonNull("buses")) {
                event.get("buses").forEach(buses::add);
            }
            for (JsonNode bus : buses) {
                if (bus.get("busId").asLong() == busId && bus.hasNonNull("lat")) {
                    return bus;
                }
            }
        }
        return null;
    }
}
