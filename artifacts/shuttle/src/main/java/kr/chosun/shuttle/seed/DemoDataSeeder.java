package kr.chosun.shuttle.seed;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.domain.Route;
import kr.chosun.shuttle.domain.RouteRepository;
import kr.chosun.shuttle.domain.Stop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시연용 초기 데이터. SEED_DEMO_DATA=true 이고 노선·차량이 하나도 없을 때만 넣는다.
 * 좌표는 OpenStreetMap 기준 근사치이며 실제 셔틀 정류장 위치와 다를 수 있다.
 */
@Component
@Order(1)
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private static final String PATH_RESOURCE = "seed/chosun-loop-path.json";

    private final RouteRepository routeRepository;
    private final BusRepository busRepository;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AppProperties props;

    public DemoDataSeeder(RouteRepository routeRepository, BusRepository busRepository,
            PasswordEncoder passwordEncoder, ObjectMapper objectMapper, Clock clock, AppProperties props) {
        this.routeRepository = routeRepository;
        this.busRepository = busRepository;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.props = props;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        if (!props.seedDemoData() || routeRepository.count() > 0 || busRepository.count() > 0) {
            return;
        }
        Instant now = clock.instant();

        Route route = new Route("교내 순환 (정문–본관–IT융합대학–기숙사)",
                "정문에서 출발해 본관, IT융합대학, 기숙사를 거쳐 정문으로 돌아오는 시연용 가상 노선", "#0B4DA2", true, true, now);
        route.setPathJson(readPath());
        route.getStops().add(new Stop(route, "정문", 1, 35.143862, 126.926164));
        route.getStops().add(new Stop(route, "본관", 2, 35.142628, 126.934452));
        route.getStops().add(new Stop(route, "IT융합대학", 3, 35.139916, 126.934050));
        route.getStops().add(new Stop(route, "기숙사(글로벌하우스)", 4, 35.138088, 126.934060));
        routeRepository.save(route);

        // 가상 차량은 기사 로그인 대상이 아니므로 아무도 모르는 임의 값의 해시를 넣어 둔다.
        busRepository.save(new Bus("가상 셔틀 1호", null, randomPinHash(), true, true, now));
        busRepository.save(new Bus("가상 셔틀 2호", null, randomPinHash(), true, true, now));

        String demoPin = props.demoDriverPin();
        if (demoPin != null && !demoPin.isBlank()) {
            busRepository.save(new Bus("셔틀 3호", "광주70바1234", passwordEncoder.encode(demoPin), false, true, now));
        } else {
            log.info("DEMO_DRIVER_PIN이 없어 기사 화면용 시연 차량은 만들지 않았습니다. 관리자 화면에서 차량을 등록하세요.");
        }
        log.info("시연용 노선과 차량을 등록했습니다.");
    }

    private String readPath() throws IOException {
        try (InputStream in = new ClassPathResource(PATH_RESOURCE).getInputStream()) {
            // 형식 검증을 겸해 한 번 읽었다가 공백 없는 JSON으로 다시 쓴다.
            return objectMapper.writeValueAsString(objectMapper.readValue(in, double[][].class));
        }
    }

    private String randomPinHash() {
        return passwordEncoder.encode(UUID.randomUUID().toString());
    }
}
