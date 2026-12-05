package kr.chosun.shuttle.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.Stop;
import kr.chosun.shuttle.geo.RouteGeometry.LatLng;
import kr.chosun.shuttle.geo.RouteShape;
import kr.chosun.shuttle.geo.RouteShapeService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RouteViewService {

    private final RouteRepository routeRepository;
    private final RouteShapeService shapes;

    public RouteViewService(RouteRepository routeRepository, RouteShapeService shapes) {
        this.routeRepository = routeRepository;
        this.shapes = shapes;
    }

    @Transactional(readOnly = true)
    public List<RouteView> list(boolean activeOnly) {
        List<RouteView> out = new ArrayList<>();
        for (Route route : routeRepository.findAllWithStops()) {
            if (!activeOnly || route.isActive()) {
                out.add(toView(route));
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public RouteView get(long routeId) {
        return routeRepository.findWithStopsById(routeId)
                .map(this::toView)
                .orElseThrow(() -> ApiException.notFound("노선을 찾을 수 없습니다"));
    }

    private RouteView toView(Route route) {
        Optional<RouteShape> shape = shapes.build(route);
        List<double[]> path = new ArrayList<>();
        shape.ifPresent(s -> {
            for (LatLng p : s.geometry().points()) {
                path.add(new double[] {p.lat(), p.lng()});
            }
        });
        List<RouteView.StopView> stops = new ArrayList<>();
        for (Stop stop : route.getStops()) {
            Double offset = shape.map(s -> s.stopOffsets().get(stop.getId())).orElse(null);
            stops.add(new RouteView.StopView(stop.getId(), stop.getName(), stop.getSeq(), stop.getLat(),
                    stop.getLng(), offset));
        }
        return new RouteView(route.getId(), route.getName(), route.getDescription(), route.getColor(),
                route.isCircular(), route.isActive(), shape.map(s -> s.geometry().length()).orElse(null),
                route.getPathJson() != null, path, stops);
    }
}
