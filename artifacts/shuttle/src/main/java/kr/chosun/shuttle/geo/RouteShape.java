package kr.chosun.shuttle.geo;

import java.util.Map;

/** 노선 하나의 경로 계산 결과: 폴리라인과 정류장별 offset(m). */
public record RouteShape(long routeId, RouteGeometry geometry, Map<Long, Double> stopOffsets) {

    public double[] sortedStopOffsets() {
        return stopOffsets.values().stream().mapToDouble(Double::doubleValue).sorted().toArray();
    }
}
