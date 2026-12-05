package kr.chosun.shuttle.simulator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.domain.OpenTrip;
import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.TripRepository;
import kr.chosun.shuttle.geo.GeoUtils;
import kr.chosun.shuttle.geo.RouteGeometry;
import kr.chosun.shuttle.geo.RouteShape;
import kr.chosun.shuttle.geo.RouteShapeService;
import kr.chosun.shuttle.location.LocationIngestService;
import kr.chosun.shuttle.location.LocationPoint;
import kr.chosun.shuttle.trip.EndReason;
import kr.chosun.shuttle.trip.TripEndedEvent;
import kr.chosun.shuttle.trip.TripService;
import kr.chosun.shuttle.web.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 가짜 GPS 시뮬레이터. "가상 차량"으로 등록된 버스들을 노선 경로를 따라 움직이며,
 * 실제 기사 화면과 똑같은 경로(운행 시작 → 위치 수신 → 운행 종료)로 데이터를 넣는다.
 */
@Service
@Order(2)
public class SimulatorService implements ApplicationRunner {

    public record SimBusStatus(long busId, String busName, long tripId, boolean muted) {
    }

    public record Status(boolean running, Long routeId, String routeName, Double speedKmh, long tickMs,
            int virtualBusCount, List<SimBusStatus> buses) {
    }

    private static final Logger log = LoggerFactory.getLogger(SimulatorService.class);
    private static final double MIN_SPEED_KMH = 5;
    private static final double MAX_SPEED_KMH = 60;
    /** 가짜 GPS에 섞는 위치 오차(m). */
    private static final double GPS_NOISE_M = 2.5;

    private static final class SimBus {
        final OpenTrip trip;
        double offset;
        Instant dwellUntil;
        boolean muted;

        SimBus(OpenTrip trip, double offset) {
            this.trip = trip;
            this.offset = offset;
        }
    }

    private final BusRepository busRepository;
    private final RouteRepository routeRepository;
    private final TripRepository tripRepository;
    private final TripService tripService;
    private final RouteShapeService shapes;
    private final LocationIngestService ingest;
    private final Clock clock;
    private final AppProperties.Simulator config;

    private final Map<Long, SimBus> running = new LinkedHashMap<>();
    private Long routeId;
    private String routeName;
    private double speedMps;
    private Instant lastTick;

    public SimulatorService(BusRepository busRepository, RouteRepository routeRepository,
            TripRepository tripRepository, TripService tripService,
            RouteShapeService shapes, LocationIngestService ingest, Clock clock, AppProperties props) {
        this.busRepository = busRepository;
        this.routeRepository = routeRepository;
        this.tripRepository = tripRepository;
        this.tripService = tripService;
        this.shapes = shapes;
        this.ingest = ingest;
        this.clock = clock;
        this.config = props.simulator();
    }

    /** 서버가 꺼지면 시뮬레이터 상태(메모리)도 사라진다. 주인 없이 열려 있는 가상 운행을 기동 시 닫는다. */
    @Override
    public void run(ApplicationArguments args) {
        for (OpenTrip orphan : tripRepository.findOpenOfSimulatedBuses()) {
            tripService.end(orphan.tripId(), EndReason.SERVER_RESTART);
        }
        if (config.autostart()) {
            autostart();
        }
    }

    /** 활성 노선 중 id가 가장 작은 것부터 시도해 처음 성공한 노선에서 켠다. 실패해도 서버 기동은 막지 않는다. */
    private void autostart() {
        List<Route> routes = routeRepository.findAll().stream()
                .filter(Route::isActive)
                .sorted(java.util.Comparator.comparing(Route::getId))
                .toList();
        for (Route route : routes) {
            try {
                start(route.getId(), null);
                log.info("시뮬레이터 자동 시작 (SIMULATOR_AUTOSTART): route={}", route.getId());
                return;
            } catch (ApiException e) {
                log.info("노선 {}에서는 시뮬레이터를 켤 수 없음: {}", route.getId(), e.getMessage());
            }
        }
        log.warn("SIMULATOR_AUTOSTART가 켜져 있지만 시뮬레이션할 수 있는 노선이나 가상 차량이 없습니다.");
    }

    public synchronized Status start(long routeId, Double speedKmh) {
        double kmh = speedKmh == null ? config.defaultSpeedKmh() : speedKmh;
        if (!(kmh >= MIN_SPEED_KMH && kmh <= MAX_SPEED_KMH)) {
            throw ApiException.badRequest("속도는 5~60km/h 사이로 입력해 주세요");
        }
        RouteShape shape = shapes.get(routeId)
                .orElseThrow(() -> ApiException.conflict("정류장이 2개 이상 등록된 노선만 시뮬레이션할 수 있습니다"));
        List<Bus> buses = busRepository.findByActiveTrueAndSimulatedTrueOrderByIdAsc();
        if (buses.isEmpty()) {
            throw ApiException.conflict("가상 차량이 없습니다. 차량 탭에서 '가상 차량'을 먼저 등록해 주세요");
        }
        stopInternal();

        double length = shape.geometry().length();
        try {
            for (int i = 0; i < buses.size(); i++) {
                Bus bus = buses.get(i);
                // 서버 재시작 정리 이후에 남아 있을 리 없지만, 열린 운행이 있으면 닫고 새로 시작한다.
                tripService.findOpenByBus(bus.getId()).ifPresent(t -> tripService.end(t.tripId(), EndReason.SIMULATOR));
                OpenTrip trip = tripService.start(bus.getId(), routeId);
                // 차량들을 노선 위에 고르게 띄워 놓는다.
                running.put(bus.getId(), new SimBus(trip, length * i / buses.size()));
                this.routeName = trip.routeName();
            }
        } catch (RuntimeException e) {
            stopInternal();
            throw e;
        }
        this.routeId = routeId;
        this.speedMps = kmh / 3.6;
        this.lastTick = clock.instant();
        log.info("시뮬레이터 시작: route={} buses={} speed={}km/h", routeId, running.size(), kmh);
        tick();
        return status();
    }

    public synchronized Status stop() {
        stopInternal();
        return status();
    }

    public synchronized Status setMuted(long busId, boolean muted) {
        SimBus bus = running.get(busId);
        if (bus == null) {
            throw ApiException.conflict("시뮬레이터에서 운행 중인 차량이 아닙니다");
        }
        bus.muted = muted;
        return status();
    }

    public synchronized Status status() {
        List<SimBusStatus> buses = new ArrayList<>();
        for (SimBus b : running.values()) {
            buses.add(new SimBusStatus(b.trip.busId(), b.trip.busName(), b.trip.tripId(), b.muted));
        }
        boolean on = !running.isEmpty();
        return new Status(on, on ? routeId : null, on ? routeName : null, on ? speedMps * 3.6 : null,
                config.tickMs(), busRepository.findByActiveTrueAndSimulatedTrueOrderByIdAsc().size(), buses);
    }

    @Scheduled(fixedRateString = "${app.simulator.tick-ms}")
    public synchronized void tick() {
        if (running.isEmpty()) {
            return;
        }
        Optional<RouteShape> shape = shapes.get(routeId);
        if (shape.isEmpty()) {
            log.warn("시뮬레이션 중인 노선의 경로를 만들 수 없어 시뮬레이터를 중지합니다 (route={})", routeId);
            stopInternal();
            return;
        }
        RouteGeometry geometry = shape.get().geometry();
        double[] stopOffsets = shape.get().sortedStopOffsets();
        Instant now = clock.instant();
        // 스케줄이 밀려도 한 번에 너무 멀리 건너뛰지 않게 한다.
        double dt = Math.min(Duration.between(lastTick, now).toMillis() / 1000.0, config.tickMs() * 3 / 1000.0);
        lastTick = now;

        for (SimBus bus : new ArrayList<>(running.values())) {
            boolean dwelling = bus.dwellUntil != null && now.isBefore(bus.dwellUntil);
            if (!dwelling && dt > 0) {
                advance(bus, geometry, stopOffsets, dt, now);
                dwelling = bus.dwellUntil != null && now.isBefore(bus.dwellUntil);
            }
            if (bus.muted) {
                continue;
            }
            RouteGeometry.Position p = geometry.positionAt(bus.offset);
            ThreadLocalRandom random = ThreadLocalRandom.current();
            double lat = p.lat() + Math.toDegrees(random.nextGaussian() * GPS_NOISE_M / GeoUtils.EARTH_RADIUS_M);
            double lng = p.lng() + Math.toDegrees(random.nextGaussian() * GPS_NOISE_M
                    / (GeoUtils.EARTH_RADIUS_M * Math.cos(Math.toRadians(p.lat()))));
            try {
                ingest.ingest(bus.trip, List.of(new LocationPoint(lat, lng, dwelling ? 0.0 : speedMps,
                        p.headingDeg(), GPS_NOISE_M * 2, now)));
            } catch (RuntimeException e) {
                log.error("시뮬레이터 위치 전송 실패 (bus={})", bus.trip.busName(), e);
            }
        }
    }

    /** 관리자 강제 종료나 자동 종료로 운행이 닫히면 해당 가상 차량을 내려놓는다. */
    @EventListener
    public synchronized void onTripEnded(TripEndedEvent event) {
        SimBus bus = running.get(event.busId());
        if (bus != null && bus.trip.tripId() == event.tripId()) {
            running.remove(event.busId());
        }
    }

    private void advance(SimBus bus, RouteGeometry geometry, double[] stopOffsets, double dt, Instant now) {
        double step = speedMps * dt * (0.9 + 0.2 * ThreadLocalRandom.current().nextDouble());
        // 이번 이동으로 지나치게 되는 가장 가까운 정류장이 있으면 거기서 멈춰 정차한다.
        double toStop = Double.MAX_VALUE;
        for (double s : stopOffsets) {
            double d = geometry.forwardDistance(bus.offset, s);
            if (d > 0.5 && d <= step && d < toStop) {
                toStop = d;
            }
        }
        if (toStop != Double.MAX_VALUE) {
            bus.offset += toStop;
            bus.dwellUntil = now.plusSeconds(config.dwellSeconds());
        } else {
            bus.offset += step;
        }
        double length = geometry.length();
        if (geometry.circular()) {
            bus.offset %= length;
        } else if (bus.offset >= length) {
            // 순환이 아닌 노선은 종점에서 잠시 정차한 뒤 기점에서 다시 출발한다.
            bus.offset = 0;
            bus.dwellUntil = now.plusSeconds(config.dwellSeconds());
        }
    }

    private void stopInternal() {
        List<SimBus> buses = new ArrayList<>(running.values());
        running.clear();
        for (SimBus bus : buses) {
            tripService.end(bus.trip.tripId(), EndReason.SIMULATOR);
        }
        if (!buses.isEmpty()) {
            log.info("시뮬레이터 중지: 운행 {}건 종료", buses.size());
        }
    }
}
