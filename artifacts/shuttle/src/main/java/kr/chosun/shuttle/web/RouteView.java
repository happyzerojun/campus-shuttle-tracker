package kr.chosun.shuttle.web;

import java.util.List;

/**
 * 화면에 내려 주는 노선 정보.
 *
 * @param lengthM    경로 길이(m). 경로를 만들 수 없으면(정류장 2개 미만) null
 * @param customPath 도로를 따라 그린 경로가 저장돼 있는지(false면 정류장 직선 연결)
 * @param path       지도에 그릴 좌표 [[lat,lng],...]
 */
public record RouteView(long id, String name, String description, String color, boolean circular, boolean active,
        Double lengthM, boolean customPath, List<double[]> path, List<StopView> stops) {

    /** @param offsetM 노선 시작점에서 이 정류장까지 경로를 따라 잰 거리(m) */
    public record StopView(long id, String name, int seq, double lat, double lng, Double offsetM) {
    }
}
