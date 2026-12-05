package kr.chosun.shuttle.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/**
 * 위치 이력(append-only). 쓰기는 JPA가 아니라 LocationHistoryBuffer의 JDBC 배치 INSERT로 한다.
 * (IDENTITY 키는 Hibernate가 INSERT를 배치로 묶지 못하기 때문.) 이 엔티티는 조회와 스키마 검증용이다.
 */
@Entity
@Immutable
@Table(name = "location_history")
public class LocationHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "bus_id", nullable = false)
    private Long busId;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Column(nullable = false)
    private double lat;

    @Column(nullable = false)
    private double lng;

    @Column(name = "speed_mps")
    private Double speedMps;

    @Column(name = "heading_deg")
    private Double headingDeg;

    @Column(name = "accuracy_m")
    private Double accuracyM;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    protected LocationHistory() {
    }

    public Long getId() {
        return id;
    }

    public Long getBusId() {
        return busId;
    }

    public Long getTripId() {
        return tripId;
    }

    public double getLat() {
        return lat;
    }

    public double getLng() {
        return lng;
    }

    public Double getSpeedMps() {
        return speedMps;
    }

    public Double getHeadingDeg() {
        return headingDeg;
    }

    public Double getAccuracyM() {
        return accuracyM;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
