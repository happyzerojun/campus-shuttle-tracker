package kr.chosun.shuttle.web;

import java.time.Clock;
import java.util.UUID;

import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.Stop;
import kr.chosun.shuttle.domain.StopRepository;
import kr.chosun.shuttle.domain.TripRepository;
import kr.chosun.shuttle.geo.GeoUtils;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 관리자의 노선·정류장·차량 등록/수정/삭제. */
@Service
public class AdminCatalogService {

    private static final String DEFAULT_COLOR = "#0B4DA2";

    private final RouteRepository routeRepository;
    private final StopRepository stopRepository;
    private final BusRepository busRepository;
    private final TripRepository tripRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public AdminCatalogService(RouteRepository routeRepository, StopRepository stopRepository,
            BusRepository busRepository, TripRepository tripRepository, PasswordEncoder passwordEncoder,
            Clock clock) {
        this.routeRepository = routeRepository;
        this.stopRepository = stopRepository;
        this.busRepository = busRepository;
        this.tripRepository = tripRepository;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Transactional
    public long createRoute(String name, String description, String color, boolean circular) {
        Route route = new Route(name.trim(), blankToNull(description), color == null ? DEFAULT_COLOR : color,
                circular, true, clock.instant());
        return routeRepository.saveAndFlush(route).getId();
    }

    @Transactional
    public void updateRoute(long id, String name, String description, String color, boolean circular,
            boolean active) {
        Route route = route(id);
        route.setName(name.trim());
        route.setDescription(blankToNull(description));
        if (color != null) {
            route.setColor(color);
        }
        route.setCircular(circular);
        route.setActive(active);
        routeRepository.saveAndFlush(route);
    }

    /** 도로를 따라 그린 경로를 지우고 정류장을 순서대로 직선 연결한 경로로 되돌린다. */
    @Transactional
    public void clearRoutePath(long id) {
        route(id).setPathJson(null);
    }

    @Transactional
    public void deleteRoute(long id) {
        Route route = route(id);
        if (tripRepository.existsByRouteId(id)) {
            throw ApiException.conflict("운행 기록이 있는 노선은 삭제할 수 없습니다. 대신 '운영 중지'로 바꿔 주세요");
        }
        routeRepository.delete(route);
    }

    @Transactional
    public long addStop(long routeId, String name, double lat, double lng, Integer seq) {
        requireValid(lat, lng);
        Route route = routeRepository.findWithStopsById(routeId)
                .orElseThrow(() -> ApiException.notFound("노선을 찾을 수 없습니다"));
        int nextSeq = route.getStops().stream().mapToInt(Stop::getSeq).max().orElse(0) + 1;
        Stop stop = new Stop(route, name.trim(), seq == null ? nextSeq : seq, lat, lng);
        return stopRepository.saveAndFlush(stop).getId();
    }

    /** @return 정류장이 속한 노선 ID */
    @Transactional
    public long updateStop(long stopId, String name, double lat, double lng, int seq) {
        requireValid(lat, lng);
        Stop stop = stop(stopId);
        stop.setName(name.trim());
        stop.setLat(lat);
        stop.setLng(lng);
        stop.setSeq(seq);
        return stop.getRoute().getId();
    }

    /** @return 정류장이 속했던 노선 ID */
    @Transactional
    public long deleteStop(long stopId) {
        Stop stop = stop(stopId);
        long routeId = stop.getRoute().getId();
        stopRepository.delete(stop);
        return routeId;
    }

    @Transactional
    public long createBus(String name, String plateNumber, String pin, boolean simulated) {
        String pinHash;
        if (simulated) {
            // 가상 차량은 기사 로그인 대상이 아니다. 아무도 모르는 값의 해시를 넣어 둔다.
            pinHash = passwordEncoder.encode(UUID.randomUUID().toString());
        } else {
            if (pin == null) {
                throw ApiException.badRequest("기사 PIN을 입력해 주세요 (숫자 4~8자리)");
            }
            pinHash = passwordEncoder.encode(pin);
        }
        Bus bus = new Bus(name.trim(), blankToNull(plateNumber), pinHash, simulated, true, clock.instant());
        return busRepository.saveAndFlush(bus).getId();
    }

    @Transactional
    public void updateBus(long id, String name, String plateNumber, boolean active, String newPin) {
        Bus bus = bus(id);
        bus.setName(name.trim());
        bus.setPlateNumber(blankToNull(plateNumber));
        bus.setActive(active);
        if (newPin != null && !bus.isSimulated()) {
            // PIN을 바꾸면 이전 PIN으로 발급된 기사 토큰은 지문이 달라져 즉시 무효가 된다.
            bus.setPinHash(passwordEncoder.encode(newPin));
        }
        busRepository.saveAndFlush(bus);
    }

    @Transactional
    public void deleteBus(long id) {
        Bus bus = bus(id);
        if (tripRepository.existsByBusId(id)) {
            throw ApiException.conflict("운행 기록이 있는 차량은 삭제할 수 없습니다. 대신 '사용 중지'로 바꿔 주세요");
        }
        busRepository.delete(bus);
    }

    private Route route(long id) {
        return routeRepository.findById(id).orElseThrow(() -> ApiException.notFound("노선을 찾을 수 없습니다"));
    }

    private Stop stop(long id) {
        return stopRepository.findById(id).orElseThrow(() -> ApiException.notFound("정류장을 찾을 수 없습니다"));
    }

    private Bus bus(long id) {
        return busRepository.findById(id).orElseThrow(() -> ApiException.notFound("차량을 찾을 수 없습니다"));
    }

    private static void requireValid(double lat, double lng) {
        if (!GeoUtils.isValidLatLng(lat, lng)) {
            throw ApiException.badRequest("위도·경도 값이 올바르지 않습니다");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
