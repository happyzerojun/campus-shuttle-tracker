package kr.chosun.shuttle.trip;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.domain.OpenTrip;
import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.Trip;
import kr.chosun.shuttle.domain.TripRepository;
import kr.chosun.shuttle.geo.RouteShapeService;
import kr.chosun.shuttle.location.LiveBroadcaster;
import kr.chosun.shuttle.location.LiveViewFactory;
import kr.chosun.shuttle.location.ProgressTracker;
import kr.chosun.shuttle.web.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 운행 시작/종료. */
@Service
public class TripService {

    private static final Logger log = LoggerFactory.getLogger(TripService.class);
    private static final String ONE_OPEN_TRIP_INDEX = "uq_trip_one_open_per_bus";

    private static final String IDLE_OPEN_TRIPS = """
            SELECT t.id
            FROM trip t
            LEFT JOIN bus_location_latest l ON l.bus_id = t.bus_id AND l.trip_id = t.id
            WHERE t.ended_at IS NULL AND COALESCE(l.received_at, t.started_at) < ?
            """;

    private final TripRepository tripRepository;
    private final BusRepository busRepository;
    private final RouteRepository routeRepository;
    private final RouteShapeService shapes;
    private final ProgressTracker tracker;
    private final LiveViewFactory views;
    private final LiveBroadcaster broadcaster;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Duration autoEndAfter;

    public TripService(TripRepository tripRepository, BusRepository busRepository, RouteRepository routeRepository,
            RouteShapeService shapes, ProgressTracker tracker, LiveViewFactory views, LiveBroadcaster broadcaster,
            ApplicationEventPublisher events, JdbcTemplate jdbc, Clock clock, AppProperties props) {
        this.tripRepository = tripRepository;
        this.busRepository = busRepository;
        this.routeRepository = routeRepository;
        this.shapes = shapes;
        this.tracker = tracker;
        this.views = views;
        this.broadcaster = broadcaster;
        this.events = events;
        this.jdbc = jdbc;
        this.clock = clock;
        this.autoEndAfter = Duration.ofMinutes(props.trip().autoEndAfterMinutes());
    }

    /**
     * 운행을 시작한다. "이미 열린 운행이 있는지"를 미리 조회해서 막지 않고, INSERT가 부분 유니크 인덱스에
     * 걸리는지로 판단한다. 조회 후 삽입 방식은 동시에 두 요청이 오면 둘 다 통과할 수 있기 때문이다.
     */
    public OpenTrip start(long busId, long routeId) {
        Bus bus = busRepository.findById(busId).orElseThrow(() -> ApiException.notFound("차량을 찾을 수 없습니다"));
        if (!bus.isActive()) {
            throw ApiException.conflict("사용 중지된 차량입니다");
        }
        Route route = routeRepository.findById(routeId)
                .orElseThrow(() -> ApiException.notFound("노선을 찾을 수 없습니다"));
        if (!route.isActive()) {
            throw ApiException.conflict("운영하지 않는 노선입니다");
        }
        if (shapes.get(routeId).isEmpty()) {
            throw ApiException.conflict("정류장이 2개 이상 등록된 노선만 운행할 수 있습니다");
        }
        Trip trip;
        try {
            trip = tripRepository.saveAndFlush(new Trip(bus, route, clock.instant()));
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(ONE_OPEN_TRIP_INDEX)) {
                throw ApiException.conflict("이 차량은 이미 운행 중입니다. 기존 운행을 먼저 종료해 주세요");
            }
            throw e;
        }
        OpenTrip open = new OpenTrip(trip.getId(), bus.getId(), bus.getName(), route.getId(), route.getName(),
                trip.getStartedAt());
        broadcaster.tripStarted(views.withoutLocation(open.busId(), open.busName(), open.tripId(), open.routeId()));
        log.info("운행 시작: trip={} bus={} route={}", open.tripId(), open.busName(), open.routeName());
        return open;
    }

    /** @return 이 호출로 종료됐으면 true, 이미 종료돼 있었으면 false */
    public boolean end(long tripId, String reason) {
        Optional<OpenTrip> open = tripRepository.findOpenById(tripId);
        if (open.isEmpty() || tripRepository.endIfOpen(tripId, clock.instant(), reason) == 0) {
            return false;
        }
        tracker.remove(tripId);
        broadcaster.tripEnded(open.get().busId(), tripId);
        events.publishEvent(new TripEndedEvent(tripId, open.get().busId(), reason));
        log.info("운행 종료: trip={} bus={} reason={}", tripId, open.get().busName(), reason);
        return true;
    }

    public Optional<OpenTrip> findOpenByBus(long busId) {
        return tripRepository.findOpenByBusId(busId);
    }

    /** 종료 버튼을 누르지 않고 떠난 운행이 지도에 영원히 남지 않도록, 오래 위치가 없는 운행은 닫는다. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void endIdleTrips() {
        Instant cutoff = clock.instant().minus(autoEndAfter);
        List<Long> idle = jdbc.queryForList(IDLE_OPEN_TRIPS, Long.class, Timestamp.from(cutoff));
        for (Long tripId : idle) {
            end(tripId, EndReason.TIMEOUT);
        }
    }
}
