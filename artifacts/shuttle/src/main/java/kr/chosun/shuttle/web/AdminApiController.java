package kr.chosun.shuttle.web;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import kr.chosun.shuttle.auth.AuthService;
import kr.chosun.shuttle.auth.TokenService.Issued;
import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.geo.RouteShapeService;
import kr.chosun.shuttle.location.LiveBroadcaster;
import kr.chosun.shuttle.location.ProgressTracker;
import kr.chosun.shuttle.simulator.SimulatorService;
import kr.chosun.shuttle.stats.StopWaitStatsService;
import kr.chosun.shuttle.stats.StopWaitStatsService.StopWait;
import kr.chosun.shuttle.trip.EndReason;
import kr.chosun.shuttle.trip.TripRecordService;
import kr.chosun.shuttle.trip.TripRecordService.TripRecord;
import kr.chosun.shuttle.trip.TripService;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 화면 API. 로그인을 뺀 나머지는 관리자 토큰이 필요하다. */
@RestController
public class AdminApiController {

    private static final String PIN_PATTERN = "\\d{4,8}";
    private static final String PIN_MESSAGE = "PIN은 숫자 4~8자리로 입력해 주세요";
    private static final String COLOR_PATTERN = "#[0-9a-fA-F]{6}";
    private static final int MAX_STATS_DAYS = 31;

    public record LoginRequest(@NotBlank(message = "PIN을 입력해 주세요") String pin) {
    }

    public record LoginResponse(String token, long expiresAtMs) {
    }

    public record RouteRequest(
            @NotBlank(message = "노선 이름을 입력해 주세요") @Size(max = 100, message = "노선 이름은 100자 이내로 입력해 주세요")
            String name,
            @Size(max = 500, message = "설명은 500자 이내로 입력해 주세요") String description,
            @Pattern(regexp = COLOR_PATTERN, message = "색상은 #RRGGBB 형식으로 입력해 주세요") String color,
            Boolean circular,
            Boolean active) {
    }

    public record StopRequest(
            @NotBlank(message = "정류장 이름을 입력해 주세요") @Size(max = 100, message = "정류장 이름은 100자 이내로 입력해 주세요")
            String name,
            @NotNull(message = "위도를 입력해 주세요") Double lat,
            @NotNull(message = "경도를 입력해 주세요") Double lng,
            Integer seq) {
    }

    public record BusRequest(
            @NotBlank(message = "차량 이름을 입력해 주세요") @Size(max = 50, message = "차량 이름은 50자 이내로 입력해 주세요")
            String name,
            @Size(max = 20, message = "차량 번호는 20자 이내로 입력해 주세요") String plateNumber,
            @Pattern(regexp = PIN_PATTERN, message = PIN_MESSAGE) String pin,
            Boolean simulated,
            Boolean active) {
    }

    public record BusView(long id, String name, String plateNumber, boolean simulated, boolean active) {
    }

    public record IdResponse(long id) {
    }

    public record StopStat(long stopId, String stopName, int seq, long visits, long headways,
            Double avgHeadwaySeconds, Double avgWaitSeconds) {
    }

    public record StatsResponse(long routeId, String routeName, LocalDate from, LocalDate to, int stopRadiusMeters,
            int maxHeadwayMinutes, List<StopStat> stops) {
    }

    public record SimulatorStartRequest(@NotNull(message = "노선을 선택해 주세요") Long routeId, Double speedKmh) {
    }

    public record MuteRequest(@NotNull Boolean muted) {
    }

    private final AuthService auth;
    private final AdminCatalogService catalog;
    private final RouteViewService routes;
    private final BusRepository busRepository;
    private final TripService trips;
    private final TripRecordService tripRecords;
    private final StopWaitStatsService stats;
    private final SimulatorService simulator;
    private final RouteShapeService shapes;
    private final ProgressTracker tracker;
    private final LiveBroadcaster broadcaster;
    private final Clock clock;
    private final AppProperties props;

    public AdminApiController(AuthService auth, AdminCatalogService catalog, RouteViewService routes,
            BusRepository busRepository, TripService trips, TripRecordService tripRecords,
            StopWaitStatsService stats, SimulatorService simulator, RouteShapeService shapes,
            ProgressTracker tracker, LiveBroadcaster broadcaster, Clock clock, AppProperties props) {
        this.auth = auth;
        this.catalog = catalog;
        this.routes = routes;
        this.busRepository = busRepository;
        this.trips = trips;
        this.tripRecords = tripRecords;
        this.stats = stats;
        this.simulator = simulator;
        this.shapes = shapes;
        this.tracker = tracker;
        this.broadcaster = broadcaster;
        this.clock = clock;
        this.props = props;
    }

    @PostMapping("/v1/admin/login")
    LoginResponse login(@Valid @RequestBody LoginRequest request) {
        Issued issued = auth.loginAdmin(request.pin());
        return new LoginResponse(issued.token(), issued.expiresAt().toEpochMilli());
    }

    // ---- 노선 · 정류장 ----

    @GetMapping("/v1/admin/routes")
    List<RouteView> listRoutes() {
        return routes.list(false);
    }

    @PostMapping("/v1/admin/routes")
    IdResponse createRoute(@Valid @RequestBody RouteRequest request) {
        long id = catalog.createRoute(request.name(), request.description(), request.color(),
                request.circular() == null || request.circular());
        routeChanged(id);
        return new IdResponse(id);
    }

    @PutMapping("/v1/admin/routes/{id}")
    void updateRoute(@PathVariable long id, @Valid @RequestBody RouteRequest request) {
        catalog.updateRoute(id, request.name(), request.description(), request.color(),
                request.circular() == null || request.circular(), request.active() == null || request.active());
        routeChanged(id);
    }

    @PostMapping("/v1/admin/routes/{id}/path/reset")
    void resetRoutePath(@PathVariable long id) {
        catalog.clearRoutePath(id);
        routeChanged(id);
    }

    @DeleteMapping("/v1/admin/routes/{id}")
    void deleteRoute(@PathVariable long id) {
        catalog.deleteRoute(id);
        routeChanged(id);
    }

    @PostMapping("/v1/admin/routes/{routeId}/stops")
    IdResponse addStop(@PathVariable long routeId, @Valid @RequestBody StopRequest request) {
        long id = catalog.addStop(routeId, request.name(), request.lat(), request.lng(), request.seq());
        routeChanged(routeId);
        return new IdResponse(id);
    }

    @PutMapping("/v1/admin/stops/{id}")
    void updateStop(@PathVariable long id, @Valid @RequestBody StopRequest request) {
        if (request.seq() == null) {
            throw ApiException.badRequest("정류장 순서를 입력해 주세요");
        }
        routeChanged(catalog.updateStop(id, request.name(), request.lat(), request.lng(), request.seq()));
    }

    @DeleteMapping("/v1/admin/stops/{id}")
    void deleteStop(@PathVariable long id) {
        routeChanged(catalog.deleteStop(id));
    }

    // ---- 차량 ----

    @GetMapping("/v1/admin/buses")
    List<BusView> listBuses() {
        List<BusView> out = new ArrayList<>();
        for (Bus bus : busRepository.findAllByOrderByNameAsc()) {
            out.add(new BusView(bus.getId(), bus.getName(), bus.getPlateNumber(), bus.isSimulated(), bus.isActive()));
        }
        return out;
    }

    @PostMapping("/v1/admin/buses")
    IdResponse createBus(@Valid @RequestBody BusRequest request) {
        return new IdResponse(catalog.createBus(request.name(), request.plateNumber(), request.pin(),
                Boolean.TRUE.equals(request.simulated())));
    }

    @PutMapping("/v1/admin/buses/{id}")
    void updateBus(@PathVariable long id, @Valid @RequestBody BusRequest request) {
        boolean active = request.active() == null || request.active();
        catalog.updateBus(id, request.name(), request.plateNumber(), active, request.pin());
        if (!active) {
            // 사용 중지한 차량이 지도에 계속 남지 않도록 열린 운행을 닫는다.
            trips.findOpenByBus(id).ifPresent(t -> trips.end(t.tripId(), EndReason.ADMIN));
        }
    }

    @DeleteMapping("/v1/admin/buses/{id}")
    void deleteBus(@PathVariable long id) {
        catalog.deleteBus(id);
    }

    // ---- 운행 기록 ----

    /** @param date 한국 시간 기준 날짜. 없으면 오늘 */
    @GetMapping("/v1/admin/trips")
    List<TripRecord> trips(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return tripRecords.findByDay(date == null ? today() : date);
    }

    @PostMapping("/v1/admin/trips/{id}/end")
    Map<String, Boolean> endTrip(@PathVariable long id) {
        return Map.of("ended", trips.end(id, EndReason.ADMIN));
    }

    // ---- 통계 ----

    @GetMapping("/v1/admin/stats/stop-wait")
    StatsResponse stopWait(@RequestParam long routeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate end = to == null ? today() : to;
        LocalDate start = from == null ? end : from;
        if (start.isAfter(end)) {
            throw ApiException.badRequest("시작일이 종료일보다 늦습니다");
        }
        if (ChronoUnit.DAYS.between(start, end) >= MAX_STATS_DAYS) {
            throw ApiException.badRequest("통계 기간은 최대 " + MAX_STATS_DAYS + "일까지 조회할 수 있습니다");
        }
        RouteView route = routes.get(routeId);
        Map<Long, StopWait> byStop = stats.compute(routeId, start, end);
        List<StopStat> out = new ArrayList<>();
        for (RouteView.StopView stop : route.stops()) {
            StopWait w = byStop.get(stop.id());
            out.add(w == null
                    ? new StopStat(stop.id(), stop.name(), stop.seq(), 0, 0, null, null)
                    : new StopStat(stop.id(), stop.name(), stop.seq(), w.visits(), w.headways(),
                            w.avgHeadwaySeconds(), w.avgWaitSeconds()));
        }
        return new StatsResponse(routeId, route.name(), start, end, (int) props.stats().stopRadiusMeters(),
                props.stats().maxHeadwayMinutes(), out);
    }

    // ---- 시뮬레이터 ----

    @GetMapping("/v1/admin/simulator")
    SimulatorService.Status simulatorStatus() {
        return simulator.status();
    }

    @PostMapping("/v1/admin/simulator/start")
    SimulatorService.Status simulatorStart(@Valid @RequestBody SimulatorStartRequest request) {
        return simulator.start(request.routeId(), request.speedKmh());
    }

    @PostMapping("/v1/admin/simulator/stop")
    SimulatorService.Status simulatorStop() {
        return simulator.stop();
    }

    /** 가상 차량 한 대의 위치 전송만 멈춰 학생 화면의 "신호 끊김" 표시를 시연한다. */
    @PostMapping("/v1/admin/simulator/buses/{busId}/mute")
    SimulatorService.Status simulatorMute(@PathVariable long busId, @Valid @RequestBody MuteRequest request) {
        return simulator.setMuted(busId, request.muted());
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(props.zone()));
    }

    /** 노선 모양이 바뀌면 계산 캐시와 진행 거리를 버리고, 열려 있는 학생 화면에 다시 불러오라고 알린다. */
    private void routeChanged(long routeId) {
        shapes.invalidate(routeId);
        tracker.clear();
        broadcaster.routesChanged();
    }
}
