package kr.chosun.shuttle.config;

import java.time.ZoneId;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** application.yml의 app.* 설정. 필수 값이 빠지면 기동 단계에서 실패한다. */
@ConfigurationProperties(prefix = "app")
@Validated
public record AppProperties(
        @NotBlank(message = "환경 변수 ADMIN_PIN이 설정되지 않았습니다")
        @Size(min = 4, message = "ADMIN_PIN은 4자 이상이어야 합니다") String adminPin,
        @NotBlank(message = "환경 변수 SESSION_SECRET이 설정되지 않았습니다")
        @Size(min = 16, message = "SESSION_SECRET은 16자 이상이어야 합니다") String tokenSecret,
        boolean seedDemoData,
        String demoDriverPin,
        @NotNull ZoneId zone,
        @Positive int tokenTtlHours,
        @NotNull @Valid Location location,
        @NotNull @Valid Eta eta,
        @NotNull @Valid History history,
        @NotNull @Valid Simulator simulator,
        @NotNull @Valid Stats stats,
        @NotNull @Valid Trip trip) {

    public record Location(
            @Positive int staleAfterSeconds,
            @Min(0) int maxFutureSkewSeconds,
            @Min(1) @Max(1000) int maxBatchSize) {
    }

    public record Eta(
            @Positive double defaultSpeedMps,
            @Positive int speedWindowSeconds,
            @Positive double minMovingSpeedMps) {
    }

    public record History(
            @Positive long flushIntervalMs,
            @Positive int batchSize,
            @Positive int maxBufferSize) {
    }

    public record Simulator(
            @Positive long tickMs,
            @Positive double defaultSpeedKmh,
            @Min(0) int dwellSeconds,
            boolean autostart) {
    }

    public record Stats(
            @Positive double stopRadiusMeters,
            @Positive int visitGapSeconds,
            @Positive int maxHeadwayMinutes) {
    }

    public record Trip(@Positive int autoEndAfterMinutes) {
    }
}
