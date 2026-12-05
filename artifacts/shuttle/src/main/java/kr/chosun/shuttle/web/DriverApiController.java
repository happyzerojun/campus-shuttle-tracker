package kr.chosun.shuttle.web;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import kr.chosun.shuttle.auth.AuthInterceptor;
import kr.chosun.shuttle.auth.AuthService;
import kr.chosun.shuttle.auth.AuthService.DriverLogin;
import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.domain.OpenTrip;
import kr.chosun.shuttle.location.LocationIngestService;
import kr.chosun.shuttle.location.LocationIngestService.IngestResult;
import kr.chosun.shuttle.location.LocationPoint;
import kr.chosun.shuttle.trip.EndReason;
import kr.chosun.shuttle.trip.TripService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 기사 화면 API. 로그인과 차량 목록을 뺀 나머지는 기사 토큰이 필요하다. */
@RestController
public class DriverApiController {

    public record BusOption(long id, String name) {
    }

    public record LoginRequest(@NotNull(message = "차량을 선택해 주세요") Long busId,
            @NotBlank(message = "PIN을 입력해 주세요") String pin) {
    }

    public record LoginResponse(String token, long expiresAtMs, long busId, String busName) {
    }

    public record TripView(long tripId, long routeId, String routeName, long startedAtMs) {
    }

    public record RouteOption(long id, String name) {
    }

    public record StateResponse(long busId, String busName, TripView trip, List<RouteOption> routes,
            long serverTimeMs, int sendIntervalSeconds) {
    }

    public record StartTripRequest(@NotNull(message = "노선을 선택해 주세요") Long routeId) {
    }

    public record PointRequest(Double lat, Double lng, Double speedMps, Double headingDeg, Double accuracyM,
            Long recordedAtMs) {
    }

    public record LocationsRequest(@NotNull(message = "위치 목록이 없습니다") List<PointRequest> points) {
    }

    public record LocationsResponse(int accepted, int rejected, long serverTimeMs) {
    }

    /** 기사 화면의 위치 전송 주기(초). */
    private static final int SEND_INTERVAL_SECONDS = 5;

    private final AuthService auth;
    private final BusRepository busRepository;
    private final TripService trips;
    private final RouteViewService routes;
    private final LocationIngestService ingest;
    private final Clock clock;
    private final int maxBatchSize;

    public DriverApiController(AuthService auth, BusRepository busRepository, TripService trips,
            RouteViewService routes, LocationIngestService ingest, Clock clock, AppProperties props) {
        this.auth = auth;
        this.busRepository = busRepository;
        this.trips = trips;
        this.routes = routes;
        this.ingest = ingest;
        this.clock = clock;
        this.maxBatchSize = props.location().maxBatchSize();
    }

    @GetMapping("/v1/driver/buses")
    List<BusOption> buses() {
        List<BusOption> out = new ArrayList<>();
        for (Bus bus : busRepository.findByActiveTrueAndSimulatedFalseOrderByNameAsc()) {
            out.add(new BusOption(bus.getId(), bus.getName()));
        }
        return out;
    }

    @PostMapping("/v1/driver/login")
    LoginResponse login(@Valid @RequestBody LoginRequest request) {
        DriverLogin login = auth.loginDriver(request.busId(), request.pin());
        return new LoginResponse(login.issued().token(), login.issued().expiresAt().toEpochMilli(),
                login.bus().getId(), login.bus().getName());
    }

    @GetMapping("/v1/driver/state")
    StateResponse state(@RequestAttribute(AuthInterceptor.BUS_ID) Long busId,
            @RequestAttribute(AuthInterceptor.BUS_NAME) String busName) {
        List<RouteOption> options = new ArrayList<>();
        for (RouteView route : routes.list(true)) {
            if (route.lengthM() != null) {
                options.add(new RouteOption(route.id(), route.name()));
            }
        }
        TripView trip = trips.findOpenByBus(busId).map(DriverApiController::toView).orElse(null);
        return new StateResponse(busId, busName, trip, options, clock.millis(), SEND_INTERVAL_SECONDS);
    }

    @PostMapping("/v1/driver/trips")
    TripView startTrip(@RequestAttribute(AuthInterceptor.BUS_ID) Long busId,
            @Valid @RequestBody StartTripRequest request) {
        return toView(trips.start(busId, request.routeId()));
    }

    /** 이미 종료된 상태에서 다시 눌러도 오류가 아니다(네트워크 재시도 대비). */
    @PostMapping("/v1/driver/trips/current/end")
    void endTrip(@RequestAttribute(AuthInterceptor.BUS_ID) Long busId) {
        trips.findOpenByBus(busId).ifPresent(t -> trips.end(t.tripId(), EndReason.DRIVER));
    }

    @PostMapping("/v1/driver/locations")
    LocationsResponse locations(@RequestAttribute(AuthInterceptor.BUS_ID) Long busId,
            @Valid @RequestBody LocationsRequest request) {
        if (request.points().size() > maxBatchSize) {
            throw ApiException.badRequest("한 번에 보낼 수 있는 위치는 " + maxBatchSize + "건까지입니다");
        }
        OpenTrip trip = trips.findOpenByBus(busId)
                .orElseThrow(() -> ApiException.conflict("진행 중인 운행이 없습니다. 운행을 시작해 주세요"));
        List<LocationPoint> points = new ArrayList<>(request.points().size());
        int malformed = 0;
        for (PointRequest p : request.points()) {
            if (p == null || p.lat() == null || p.lng() == null || p.recordedAtMs() == null) {
                malformed++;
                continue;
            }
            points.add(new LocationPoint(p.lat(), p.lng(), inRange(p.speedMps(), 0, 70),
                    inRange(p.headingDeg(), 0, 360), inRange(p.accuracyM(), 0, 100_000),
                    Instant.ofEpochMilli(p.recordedAtMs())));
        }
        IngestResult result = ingest.ingest(trip, points);
        return new LocationsResponse(result.accepted(), result.rejected() + malformed, clock.millis());
    }

    private static TripView toView(OpenTrip trip) {
        return new TripView(trip.tripId(), trip.routeId(), trip.routeName(), trip.startedAt().toEpochMilli());
    }

    /** 범위를 벗어난 부가 값(속도·방향·정확도)은 위치 자체를 버리지 않고 값만 비운다. */
    private static Double inRange(Double value, double min, double max) {
        return value != null && Double.isFinite(value) && value >= min && value <= max ? value : null;
    }
}
