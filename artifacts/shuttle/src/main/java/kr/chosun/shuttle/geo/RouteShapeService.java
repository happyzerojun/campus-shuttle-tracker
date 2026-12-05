package kr.chosun.shuttle.geo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.Stop;
import kr.chosun.shuttle.geo.RouteGeometry.LatLng;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 노선별 경로 계산 결과를 메모리에 캐시한다. 위치 수신마다 쓰이므로 매번 DB에서 다시 만들지 않는다.
 * 관리자가 노선/정류장을 바꾸면 invalidate로 비운다.
 */
@Service
public class RouteShapeService {

    private final RouteRepository routeRepository;
    private final ObjectMapper objectMapper;
    private final Map<Long, Optional<RouteShape>> cache = new ConcurrentHashMap<>();

    public RouteShapeService(RouteRepository routeRepository, ObjectMapper objectMapper) {
        this.routeRepository = routeRepository;
        this.objectMapper = objectMapper;
    }

    /** 경로를 만들 수 없는 노선(정류장 2개 미만이고 경로도 없음)은 빈 값을 돌려준다. */
    @Transactional(readOnly = true)
    public Optional<RouteShape> get(long routeId) {
        Optional<RouteShape> cached = cache.get(routeId);
        if (cached != null) {
            return cached;
        }
        Optional<RouteShape> built = routeRepository.findWithStopsById(routeId).flatMap(this::build);
        cache.put(routeId, built);
        return built;
    }

    public void invalidate(long routeId) {
        cache.remove(routeId);
    }

    public Optional<RouteShape> build(Route route) {
        List<Stop> stops = route.getStops();
        List<LatLng> stopPoints = new ArrayList<>(stops.size());
        for (Stop s : stops) {
            stopPoints.add(new LatLng(s.getLat(), s.getLng()));
        }
        List<LatLng> path = route.getPathJson() != null ? parsePath(route.getPathJson()) : stopPoints;
        if (path.size() < 2) {
            return Optional.empty();
        }
        RouteGeometry geometry;
        try {
            geometry = new RouteGeometry(path, route.isCircular());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        double[] offsets = geometry.stopOffsets(stopPoints);
        Map<Long, Double> byStop = new LinkedHashMap<>();
        for (int i = 0; i < stops.size(); i++) {
            byStop.put(stops.get(i).getId(), offsets[i]);
        }
        return Optional.of(new RouteShape(route.getId(), geometry, byStop));
    }

    public List<LatLng> parsePath(String json) {
        try {
            double[][] raw = objectMapper.readValue(json, double[][].class);
            List<LatLng> out = new ArrayList<>(raw.length);
            for (double[] p : raw) {
                if (p.length < 2 || !GeoUtils.isValidLatLng(p[0], p[1])) {
                    throw new IllegalStateException("노선 경로 좌표가 올바르지 않습니다");
                }
                out.add(new LatLng(p[0], p[1]));
            }
            return out;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("노선 경로(path_json)를 읽을 수 없습니다", e);
        }
    }
}
