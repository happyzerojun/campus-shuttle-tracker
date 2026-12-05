package kr.chosun.shuttle.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;

import kr.chosun.shuttle.geo.RouteGeometry.LatLng;

import org.junit.jupiter.api.Test;

class RouteGeometryTest {

    // 위도 35.14 부근에서 경도 0.001도 ≈ 91m, 위도 0.001도 ≈ 111m
    private static final double LAT = 35.14;
    private static final double LNG = 126.93;

    private static LatLng east(double meters) {
        return new LatLng(LAT, LNG + meters / (111_320.0 * Math.cos(Math.toRadians(LAT))));
    }

    private static LatLng at(double eastM, double northM) {
        return new LatLng(LAT + northM / 111_320.0, east(eastM).lng());
    }

    @Test
    void 직선_경로에서_투영과_남은_거리를_구한다() {
        RouteGeometry g = new RouteGeometry(List.of(east(0), east(1000)), false);
        assertThat(g.length()).isCloseTo(1000, within(3.0));

        LatLng p = at(400, 12);
        double offset = g.project(p.lat(), p.lng(), null);
        assertThat(offset).isCloseTo(400, within(3.0));
        assertThat(g.forwardDistance(offset, g.length())).isCloseTo(600, within(5.0));
        // 비순환 노선에서 이미 지나친 지점까지의 거리는 음수다.
        assertThat(g.forwardDistance(offset, 100)).isNegative();
    }

    @Test
    void 순환_노선은_한_바퀴를_넘어_이어진다() {
        RouteGeometry g = new RouteGeometry(List.of(at(0, 0), at(500, 0), at(500, 500), at(0, 500)), true);
        assertThat(g.length()).isCloseTo(2000, within(8.0));
        // 끝에서 100m 남은 지점에서 시작 후 200m 지점까지는 앞으로 300m
        assertThat(g.forwardDistance(g.length() - 100, 200)).isCloseTo(300, within(0.001));
        assertThat(g.signedDelta(200, g.length() - 100)).isCloseTo(-300, within(0.001));
        assertThat(g.positionAt(g.length() + 250).lat()).isCloseTo(g.positionAt(250).lat(), within(1e-9));
    }

    @Test
    void 같은_도로를_왕복하는_구간에서는_직전_위치에_가까운_쪽을_고른다() {
        // (0,0) → 동쪽 600m 지점까지 갔다가 같은 길로 300m 되돌아온 뒤 북쪽으로 400m
        RouteGeometry g = new RouteGeometry(List.of(at(0, 0), at(600, 0), at(300, 0), at(300, 400)), false);
        LatLng p = at(450, 5);

        // 가는 길(offset≈450)과 오는 길(offset≈750)이 모두 후보다.
        assertThat(g.candidates(p.lat(), p.lng())).hasSize(2);
        assertThat(g.project(p.lat(), p.lng(), 400.0)).isCloseTo(450, within(4.0));
        assertThat(g.project(p.lat(), p.lng(), 700.0)).isCloseTo(750, within(4.0));
    }

    @Test
    void 정류장은_순서대로_앞_정류장_이후의_지점에_놓인다() {
        RouteGeometry g = new RouteGeometry(List.of(at(0, 0), at(600, 0), at(300, 0), at(300, 400)), false);
        // 두 번째 정류장은 왕복 구간 위에 있지만, 첫 정류장(종점 근처) 뒤에 와야 하므로 돌아오는 길 쪽으로 잡힌다.
        double[] offsets = g.stopOffsets(List.of(at(590, 0), at(450, 0), at(300, 390)));
        assertThat(offsets[0]).isCloseTo(590, within(4.0));
        assertThat(offsets[1]).isCloseTo(750, within(4.0));
        assertThat(offsets[2]).isCloseTo(1290, within(6.0));
    }

    @Test
    void 시연용_조선대_노선에서_정류장_네_곳이_순서대로_경로_위에_놓인다() throws Exception {
        List<LatLng> path = new ArrayList<>();
        try (InputStream in = getClass().getResourceAsStream("/seed/chosun-loop-path.json")) {
            for (double[] p : new ObjectMapper().readValue(in, double[][].class)) {
                path.add(new LatLng(p[0], p[1]));
            }
        }
        RouteGeometry g = new RouteGeometry(path, true);
        List<LatLng> stops = List.of(
                new LatLng(35.143862, 126.926164),
                new LatLng(35.142628, 126.934452),
                new LatLng(35.139916, 126.934050),
                new LatLng(35.138088, 126.934060));
        double[] offsets = g.stopOffsets(stops);

        assertThat(g.length()).isBetween(2_000.0, 8_000.0);
        assertThat(offsets[0]).isCloseTo(0, within(5.0));
        assertThat(offsets).isSorted();
        for (int i = 0; i < stops.size(); i++) {
            RouteGeometry.Position onPath = g.positionAt(offsets[i]);
            double gap = GeoUtils.haversineMeters(stops.get(i).lat(), stops.get(i).lng(), onPath.lat(), onPath.lng());
            assertThat(gap).as("정류장 %d과 경로 사이 거리", i + 1).isLessThan(40.0);
        }
        // 노선을 한 바퀴 따라가는 동안, 진행 방향과 직전 offset을 알면 매 지점의 offset을 그대로 되찾아야 한다
        // (같은 도로를 왕복하는 구간, 막다른 정류장에서 되돌아 나오는 지점, 같은 길을 두 번 지나는 구간 포함).
        // 되돌아 나오는 꼭짓점 바로 앞뒤 몇 m는 가는 길과 오는 길을 가르지 않으므로 그만큼의 오차는 허용한다.
        List<String> wrong = new ArrayList<>();
        Double last = null;
        for (double o = 0; o < g.length(); o += 7) {
            RouteGeometry.Position p = g.positionAt(o);
            double projected = g.project(p.lat(), p.lng(), last, p.headingDeg());
            if (Math.abs(g.signedDelta(o, projected)) > 2 * RouteGeometry.PROMINENCE_M + 1) {
                wrong.add(String.format("%.0f→%.0f %s", o, projected, g.candidates(p.lat(), p.lng())));
            }
            last = projected;
        }
        assertThat(wrong).isEmpty();

        // 방향을 모르는 채 처음 잡은 위치가 반대편 통과 지점이었더라도, 움직이는 방향을 알게 되면 바로잡힌다.
        RouteGeometry.Position onReturn = g.positionAt(offsets[2] + 50);
        double corrected = g.project(onReturn.lat(), onReturn.lng(), offsets[2] - 55, onReturn.headingDeg());
        assertThat(corrected).isCloseTo(offsets[2] + 50, within(2.0));
    }
}
