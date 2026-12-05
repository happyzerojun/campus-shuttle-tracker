package kr.chosun.shuttle.location;

/**
 * 학생 화면이 받는 버스 한 대의 실시간 상태. REST 스냅샷과 WebSocket 메시지가 같은 모양을 쓴다.
 *
 * @param lat,lng         아직 위치를 한 번도 못 받았으면 null
 * @param offsetM         노선 시작점에서 경로를 따라 잰 거리. 경로를 만들 수 없는 노선이면 null
 * @param etaSpeedMps     도착 예상에 쓸 속도
 * @param speedSource     "RECENT"(최근 이동 속도) 또는 "DEFAULT"(가정 속도)
 * @param recordedAtMs    기기 측정 시각
 * @param receivedAtMs    서버 수신 시각("신호 끊김" 판단 기준)
 */
public record BusLiveView(
        long busId,
        String busName,
        long tripId,
        long routeId,
        Double lat,
        Double lng,
        Double headingDeg,
        Double offsetM,
        double etaSpeedMps,
        String speedSource,
        Long recordedAtMs,
        Long receivedAtMs) {
}
