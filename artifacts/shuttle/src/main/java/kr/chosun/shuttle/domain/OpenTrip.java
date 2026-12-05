package kr.chosun.shuttle.domain;

import java.time.Instant;

/** 열린 운행의 식별 정보만 담은 가벼운 조회 결과. */
public record OpenTrip(long tripId, long busId, String busName, long routeId, String routeName, Instant startedAt) {
}
