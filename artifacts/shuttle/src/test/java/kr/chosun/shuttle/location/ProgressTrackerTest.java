package kr.chosun.shuttle.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.geo.RouteGeometry;
import kr.chosun.shuttle.geo.RouteGeometry.LatLng;
import kr.chosun.shuttle.location.ProgressTracker.Progress;

import org.junit.jupiter.api.Test;

class ProgressTrackerTest {

    private static final double LAT = 35.14;
    private static final double LNG = 126.93;
    private static final Instant T0 = Instant.parse("2026-03-02T00:00:00Z");

    private final RouteGeometry line = new RouteGeometry(List.of(east(0), east(2000)), false);
    private final ProgressTracker tracker = new ProgressTracker(new AppProperties(
            "0000", "0123456789abcdef", false, null, ZoneId.of("Asia/Seoul"), 12,
            new AppProperties.Location(30, 10, 100),
            new AppProperties.Eta(5.0, 90, 1.0),
            new AppProperties.History(5000, 500, 50000),
            new AppProperties.Simulator(3000, 25, 12, false),
            new AppProperties.Stats(50, 90, 60),
            new AppProperties.Trip(30)));

    private static LatLng east(double meters) {
        return new LatLng(LAT, LNG + meters / (111_320.0 * Math.cos(Math.toRadians(LAT))));
    }

    private Progress move(double meters, int atSecond) {
        LatLng p = east(meters);
        return tracker.update(1L, line, p.lat(), p.lng(), T0.plusSeconds(atSecond));
    }

    @Test
    void 최근_이동_거리와_시간으로_속도를_구한다() {
        assertThat(move(0, 0).recentSpeedMps()).isNull();
        // 관측 구간이 10초가 안 되면 아직 속도를 말하지 않는다.
        assertThat(move(40, 5).recentSpeedMps()).isNull();
        Progress p = move(160, 20);
        assertThat(p.offsetM()).isCloseTo(160, within(3.0));
        assertThat(p.recentSpeedMps()).isCloseTo(8.0, within(0.2));
    }

    @Test
    void 정차_시간이_포함되면_평균_속도가_낮아진다() {
        move(0, 0);
        move(100, 10);
        Progress p = move(100, 30);
        assertThat(p.recentSpeedMps()).isCloseTo(100 / 30.0, within(0.2));
    }

    @Test
    void 더_오래된_시각의_위치는_진행_상태를_되돌리지_않는다() {
        move(0, 0);
        move(200, 20);
        Progress late = move(50, 10);
        assertThat(late.offsetM()).isCloseTo(200, within(3.0));
    }

    @Test
    void 창_밖으로_나간_오래된_이동은_속도에서_빠진다() {
        move(0, 0);
        move(900, 60);
        // 이후 100초 동안 제자리. 속도 창(90초) 안에는 이동이 없다.
        for (int t = 70; t <= 160; t += 10) {
            move(900, t);
        }
        assertThat(move(900, 170).recentSpeedMps()).isCloseTo(0.0, within(0.01));
    }

    /** 0→1000m 갔다가 같은 길로 되돌아오는 순환 노선(전체 2000m). 한 좌표가 가는 길과 오는 길 양쪽에 놓인다. */
    private final RouteGeometry outAndBack = new RouteGeometry(List.of(east(0), east(1000), east(0)), true);

    private Progress moveOutAndBack(double meters, int atSecond) {
        LatLng p = east(meters);
        return tracker.update(2L, outAndBack, p.lat(), p.lng(), T0.plusSeconds(atSecond));
    }

    @Test
    void 왕복_구간에서는_이동_방향으로_가는_길과_오는_길을_가린다() {
        // 서쪽으로(돌아오는 방향) 달리는 버스: 600m 지점 → 500m 지점. 오는 길 기준 offset은 1400 → 1500.
        moveOutAndBack(600, 0);
        Progress p = moveOutAndBack(500, 10);
        assertThat(p.offsetM()).isCloseTo(1500, within(3.0));
        assertThat(moveOutAndBack(400, 20).offsetM()).isCloseTo(1600, within(3.0));
    }

    @Test
    void 반대편_통과_지점에서_바로잡힌_이동은_속도에_넣지_않는다() {
        moveOutAndBack(600, 0);      // 방향을 모르는 첫 위치: 가는 길(600)로 잡힌다
        moveOutAndBack(550, 5);      // 서쪽으로 이동 → 오는 길(1450)로 바로잡힘. 850m "순간 이동"은 속도가 아니다.
        moveOutAndBack(500, 10);
        Progress p = moveOutAndBack(400, 20);
        assertThat(p.offsetM()).isCloseTo(1600, within(3.0));
        assertThat(p.recentSpeedMps()).isCloseTo(10.0, within(0.3));
    }

    @Test
    void 기기가_알려_준_방위로_첫_위치부터_방향을_가린다() {
        LatLng p = east(600);
        Progress west = tracker.update(3L, outAndBack, p.lat(), p.lng(), 270.0, T0);
        assertThat(west.offsetM()).isCloseTo(1400, within(3.0));
        Progress eastbound = tracker.update(4L, outAndBack, p.lat(), p.lng(), 90.0, T0);
        assertThat(eastbound.offsetM()).isCloseTo(600, within(3.0));
    }
}
