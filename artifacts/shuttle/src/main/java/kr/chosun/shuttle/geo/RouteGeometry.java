package kr.chosun.shuttle.geo;

import java.util.ArrayList;
import java.util.List;

/**
 * 노선 경로(폴리라인) 위의 거리 계산.
 *
 * <p>"offset"은 경로 시작점에서 경로를 따라 잰 거리(m)다. 버스 위치와 정류장을 모두 offset으로 바꾸면
 * 남은 거리 = 정류장 offset - 버스 offset 이라는 단순한 뺄셈이 된다(순환 노선은 경로 길이로 나눈 나머지).
 *
 * <p>교내 노선은 같은 도로를 갔다가 되돌아오는 구간이 있어, 한 좌표에 가까운 경로 지점이 여러 개일 수 있다.
 * 그래서 투영할 때 직전 offset을 받아 "직전 위치에서 가장 조금 움직인" 후보를 고르고,
 * 이동 방향을 알면 그 방향과 반대로 흐르는 통과 지점은 뒤로 미룬다.
 */
public final class RouteGeometry {

    public record LatLng(double lat, double lng) {
    }

    public record Position(double lat, double lng, double headingDeg) {
    }

    /** 경로 위 후보 지점: offset(m), 원래 좌표로부터의 거리(m), 그 지점에서 경로가 향하는 방위(도). */
    record Candidate(double offset, double distance, double bearingDeg) {
    }

    /** 최근접 후보보다 이만큼 더 멀어도 "같은 도로 위의 다른 통과 지점" 후보로 인정한다. */
    static final double CANDIDATE_TOLERANCE_M = 25.0;
    /** GPS 흔들림으로 이 정도까지 뒤로 간 것은 역주행이 아니라 제자리로 본다. */
    static final double BACKWARD_TOLERANCE_M = 60.0;
    /** 후보 간 거리 차이가 이 값 이하면 같은 거리로 본다. */
    static final double TIE_TOLERANCE_M = 0.5;
    /** 이동 방향과 경로 방향이 이보다 크게 어긋나면 반대 방향 통과 지점으로 본다. */
    static final double WRONG_WAY_DEGREES = 120.0;
    /** 경로를 따라가는 동안 좌표와의 거리가 이만큼 멀어졌다 다시 가까워지면 별개의 통과 지점으로 본다. */
    static final double PROMINENCE_M = 6.0;

    private final double[] lat;
    private final double[] lng;
    private final double[] cumulative;
    private final boolean circular;
    private final double length;

    public RouteGeometry(List<LatLng> path, boolean circular) {
        if (path == null || path.size() < 2) {
            throw new IllegalArgumentException("경로에는 좌표가 2개 이상 필요합니다");
        }
        List<LatLng> points = new ArrayList<>(path);
        LatLng first = points.get(0);
        LatLng last = points.get(points.size() - 1);
        if (circular && GeoUtils.haversineMeters(first.lat(), first.lng(), last.lat(), last.lng()) > 1.0) {
            points.add(first);
        }
        int n = points.size();
        this.lat = new double[n];
        this.lng = new double[n];
        this.cumulative = new double[n];
        for (int i = 0; i < n; i++) {
            lat[i] = points.get(i).lat();
            lng[i] = points.get(i).lng();
            if (i > 0) {
                cumulative[i] = cumulative[i - 1] + GeoUtils.haversineMeters(lat[i - 1], lng[i - 1], lat[i], lng[i]);
            }
        }
        this.circular = circular;
        this.length = cumulative[n - 1];
        if (!(length > 0)) {
            throw new IllegalArgumentException("경로 길이가 0입니다");
        }
    }

    public double length() {
        return length;
    }

    public boolean circular() {
        return circular;
    }

    public List<LatLng> points() {
        List<LatLng> out = new ArrayList<>(lat.length);
        for (int i = 0; i < lat.length; i++) {
            out.add(new LatLng(lat[i], lng[i]));
        }
        return out;
    }

    /**
     * 좌표를 경로 위로 투영해 offset을 구한다.
     *
     * @param lastOffset 직전 offset. 모르면 null(가장 가까운 지점을 고른다).
     */
    public double project(double pLat, double pLng, Double lastOffset) {
        return project(pLat, pLng, lastOffset, null);
    }

    /**
     * @param lastOffset 직전 offset. 모르면 null(가장 가까운 지점을 고른다).
     * @param travelBearingDeg 차량이 움직이는 방위(도). 모르면 null. 왕복 구간에서 가는 길과 오는 길을 가린다.
     */
    public double project(double pLat, double pLng, Double lastOffset, Double travelBearingDeg) {
        List<Candidate> candidates = candidates(pLat, pLng);
        Candidate best = null;
        double bestCost = Double.MAX_VALUE;
        // 어떤 진행 거리 차이보다도 큰 값. 방향이 맞는 후보가 하나라도 있으면 그쪽이 이긴다.
        double wrongWayPenalty = 3 * length;
        for (Candidate c : candidates) {
            double cost = lastOffset == null ? c.distance() : progressCost(lastOffset, c.offset());
            if (travelBearingDeg != null
                    && GeoUtils.angleDifferenceDegrees(travelBearingDeg, c.bearingDeg()) > WRONG_WAY_DEGREES) {
                cost += wrongWayPenalty;
            }
            if (cost < bestCost || (cost == bestCost && best != null && c.distance() < best.distance())) {
                best = c;
                bestCost = cost;
            }
        }
        return normalize(best.offset());
    }

    /** from에서 to까지 진행 방향으로 잰 거리. 순환 노선은 항상 0 이상, 비순환은 지나쳤으면 음수. */
    public double forwardDistance(double from, double to) {
        double delta = to - from;
        if (!circular) {
            return delta;
        }
        double m = delta % length;
        return m < 0 ? m + length : m;
    }

    /** 부호 있는 이동량. 순환 노선에서 반 바퀴를 넘는 전진은 후진으로 해석한다. */
    public double signedDelta(double from, double to) {
        if (!circular) {
            return to - from;
        }
        double forward = forwardDistance(from, to);
        return forward > length / 2 ? forward - length : forward;
    }

    /** 경로 위 offset 지점의 좌표와 진행 방향. */
    public Position positionAt(double offset) {
        double o = circular ? normalize(offset) : Math.max(0, Math.min(length, offset));
        int i = segmentIndex(o);
        double segLen = cumulative[i + 1] - cumulative[i];
        double t = segLen <= 0 ? 0 : (o - cumulative[i]) / segLen;
        double pLat = lat[i] + (lat[i + 1] - lat[i]) * t;
        double pLng = lng[i] + (lng[i + 1] - lng[i]) * t;
        return new Position(pLat, pLng, GeoUtils.bearingDegrees(lat[i], lng[i], lat[i + 1], lng[i + 1]));
    }

    /**
     * 정류장들을 순서대로 경로 위에 놓는다. 같은 도로를 두 번 지나는 경우를 위해
     * 앞 정류장 이후에 나오는 첫 번째 후보를 고른다.
     */
    public double[] stopOffsets(List<LatLng> stops) {
        double[] offsets = new double[stops.size()];
        double previous = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < stops.size(); i++) {
            LatLng s = stops.get(i);
            List<Candidate> candidates = candidates(s.lat(), s.lng());
            Candidate chosen = null;
            for (Candidate c : candidates) {
                if (c.offset() >= previous - 1.0 && (chosen == null || c.offset() < chosen.offset())) {
                    chosen = c;
                }
            }
            if (chosen == null) {
                for (Candidate c : candidates) {
                    if (chosen == null || c.distance() < chosen.distance()) {
                        chosen = c;
                    }
                }
            }
            offsets[i] = normalize(chosen.offset());
            // 순환 노선의 첫 정류장이 경로 끝(=시작점 바로 앞)에 놓였다면 다음 정류장은 처음부터 찾는다.
            boolean wrappedFirst = i == 0 && circular && offsets[i] > length - 100.0;
            previous = wrappedFirst ? 0 : offsets[i];
        }
        return offsets;
    }

    private double progressCost(double lastOffset, double candidateOffset) {
        if (circular) {
            return Math.abs(signedDelta(lastOffset, candidateOffset));
        }
        double delta = candidateOffset - lastOffset;
        // 비순환 노선에서 크게 뒤로 가는 후보는 강하게 불리하게 한다.
        return delta >= -BACKWARD_TOLERANCE_M ? Math.abs(delta) : Math.abs(delta) + length;
    }

    /**
     * 좌표에 가까운 경로 지점 후보들. 경로를 따라가며 좌표와의 거리가 "골짜기"를 이루는 곳마다 하나씩 남긴다.
     *
     * <p>이어진 선분들이라도 그 사이에서 거리가 {@link #PROMINENCE_M} 이상 멀어졌다가 다시 가까워지면
     * 서로 다른 통과로 본다. 막다른 정류장에 들어갔다 같은 길로 나오는 구간이 그런 경우다.
     */
    List<Candidate> candidates(double pLat, double pLng) {
        int segments = lat.length - 1;
        double[] dist = new double[segments];
        double[] off = new double[segments];
        double[] vertexDist = new double[lat.length];
        double min = Double.MAX_VALUE;
        double cosLat = Math.cos(Math.toRadians(pLat));
        for (int i = 0; i < segments; i++) {
            // 점 P를 원점으로 하는 평면 근사(m). 교내 규모에서는 오차를 무시할 수 있다.
            double ax = Math.toRadians(lng[i] - pLng) * cosLat * GeoUtils.EARTH_RADIUS_M;
            double ay = Math.toRadians(lat[i] - pLat) * GeoUtils.EARTH_RADIUS_M;
            double bx = Math.toRadians(lng[i + 1] - pLng) * cosLat * GeoUtils.EARTH_RADIUS_M;
            double by = Math.toRadians(lat[i + 1] - pLat) * GeoUtils.EARTH_RADIUS_M;
            double dx = bx - ax;
            double dy = by - ay;
            double len2 = dx * dx + dy * dy;
            double t = len2 <= 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
            double cx = ax + dx * t;
            double cy = ay + dy * t;
            dist[i] = Math.sqrt(cx * cx + cy * cy);
            off[i] = cumulative[i] + (cumulative[i + 1] - cumulative[i]) * t;
            vertexDist[i] = Math.sqrt(ax * ax + ay * ay);
            vertexDist[i + 1] = Math.sqrt(bx * bx + by * by);
            min = Math.min(min, dist[i]);
        }
        double threshold = min + CANDIDATE_TOLERANCE_M;

        List<Pass> passes = new ArrayList<>();
        Pass current = null;
        int previous = -1;
        for (int i = 0; i < segments; i++) {
            if (dist[i] > threshold) {
                continue;
            }
            if (current != null) {
                if (previous != i - 1) {
                    // 사이의 선분이 멀리 벗어났다 돌아왔다: 별개의 통과.
                    passes.add(current);
                    current = null;
                } else {
                    // 앞 선분의 최근접점에서 이 선분의 최근접점까지 가는 길은 둘이 만나는 꼭짓점을 지난다.
                    current.peakAfterBest = Math.max(current.peakAfterBest, vertexDist[i]);
                    current.peak = Math.max(current.peak, vertexDist[i]);
                    if (current.peakAfterBest - current.distance >= PROMINENCE_M
                            && current.peakAfterBest - dist[i] >= PROMINENCE_M) {
                        passes.add(current);
                        current = null;
                    }
                }
            }
            if (current == null) {
                current = new Pass(i, off[i], dist[i]);
                current.startsAtPathStart = i == 0;
            } else if (dist[i] < current.distance - TIE_TOLERANCE_M) {
                // 거의 같은 거리라면 먼저 나온(offset이 작은) 지점을 유지한다.
                current.setBest(i, off[i], dist[i]);
            } else {
                current.peakAfterBest = Math.max(current.peakAfterBest, dist[i]);
                current.peak = Math.max(current.peak, dist[i]);
            }
            current.endsAtPathEnd = i == segments - 1;
            previous = i;
        }
        if (current != null) {
            passes.add(current);
        }
        // 순환 노선에서 경로 끝과 시작은 이어져 있다. 양쪽에 걸친 후보가 같은 골짜기라면 하나만 남긴다.
        if (circular && passes.size() > 1) {
            Pass head = passes.get(0);
            Pass tail = passes.get(passes.size() - 1);
            if (head.startsAtPathStart && tail.endsAtPathEnd) {
                double between = Math.max(vertexDist[0], Math.max(tail.peakAfterBest, head.peakBeforeBest));
                boolean separate = between - tail.distance >= PROMINENCE_M && between - head.distance >= PROMINENCE_M;
                if (!separate) {
                    passes.remove(passes.size() - 1);
                    if (tail.distance < head.distance - TIE_TOLERANCE_M) {
                        passes.set(0, tail);
                    }
                }
            }
        }
        List<Candidate> out = new ArrayList<>(passes.size());
        for (Pass pass : passes) {
            out.add(new Candidate(pass.offset, pass.distance, GeoUtils.bearingDegrees(
                    lat[pass.segment], lng[pass.segment], lat[pass.segment + 1], lng[pass.segment + 1])));
        }
        return out;
    }

    /** {@link #candidates}가 만드는 중간 상태: 한 번의 통과와 그 안에서 가장 가까운 지점. */
    private static final class Pass {
        int segment;
        double offset;
        double distance;
        /** 이 통과가 시작된 뒤 지금까지의 최대 거리. */
        double peak;
        /** 통과 시작부터 최근접 지점까지의 최대 거리, 최근접 지점 이후의 최대 거리. */
        double peakBeforeBest;
        double peakAfterBest;
        boolean startsAtPathStart;
        boolean endsAtPathEnd;

        Pass(int segment, double offset, double distance) {
            this.segment = segment;
            this.offset = offset;
            this.distance = distance;
            this.peak = distance;
            this.peakBeforeBest = distance;
            this.peakAfterBest = distance;
        }

        void setBest(int segment, double offset, double distance) {
            this.segment = segment;
            this.offset = offset;
            this.distance = distance;
            this.peakBeforeBest = peak;
            this.peakAfterBest = distance;
        }
    }

    private double normalize(double offset) {
        if (!circular) {
            return offset;
        }
        double m = offset % length;
        if (m < 0) {
            m += length;
        }
        // 길이와 같은 값은 시작점과 같은 위치다.
        return m >= length ? 0 : m;
    }

    private int segmentIndex(double offset) {
        int lo = 0;
        int hi = cumulative.length - 2;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (cumulative[mid] <= offset) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }
}
