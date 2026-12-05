package kr.chosun.shuttle.web;

import java.time.Clock;
import java.util.List;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.location.BusLiveView;
import kr.chosun.shuttle.location.LiveBusService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 학생 화면용 공개 API(로그인 없음, 읽기 전용). */
@RestController
public class PublicApiController {

    public record LiveSnapshot(long serverTimeMs, int staleAfterSeconds, List<BusLiveView> buses) {
    }

    private final RouteViewService routes;
    private final LiveBusService live;
    private final Clock clock;
    private final int staleAfterSeconds;

    public PublicApiController(RouteViewService routes, LiveBusService live, Clock clock, AppProperties props) {
        this.routes = routes;
        this.live = live;
        this.clock = clock;
        this.staleAfterSeconds = props.location().staleAfterSeconds();
    }

    @GetMapping("/v1/routes")
    List<RouteView> routes() {
        return routes.list(true);
    }

    /** 현재 운행 중인 버스 전체. 처음 열 때와 웹소켓 재연결 직후, 그리고 웹소켓이 안 될 때의 폴링에 쓴다. */
    @GetMapping("/v1/live")
    LiveSnapshot live() {
        return new LiveSnapshot(clock.millis(), staleAfterSeconds, live.snapshot());
    }
}
