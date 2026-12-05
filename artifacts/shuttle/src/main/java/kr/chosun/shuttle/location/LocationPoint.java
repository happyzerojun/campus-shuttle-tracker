package kr.chosun.shuttle.location;

import java.time.Instant;

/** 기기(또는 시뮬레이터)가 보낸 위치 한 건. */
public record LocationPoint(
        double lat,
        double lng,
        Double speedMps,
        Double headingDeg,
        Double accuracyM,
        Instant recordedAt) {
}
