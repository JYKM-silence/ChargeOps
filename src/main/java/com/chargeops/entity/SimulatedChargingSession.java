package com.chargeops.entity;

import com.chargeops.dto.OrderEndDTO;
import com.chargeops.enumeration.StopReason;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 本地模拟桩按固定 60 kWh 测试电池和开充时的设备功率走表。 */
public record SimulatedChargingSession(int status, LocalDateTime startTime, BigDecimal startMeterKwh, BigDecimal powerKw) {

    private static final BigDecimal BATTERY_KWH = new BigDecimal("60");
    private static final BigDecimal SECONDS_PER_HOUR = BigDecimal.valueOf(3600);
    private static final BigDecimal METER_TICK_KWH = new BigDecimal("0.0001");
    private static final long MAX_BILLING_SECONDS = Duration.ofDays(30).toSeconds();

    public OrderEndDTO stopAt(LocalDateTime now) {
        LocalDateTime start = startTime.truncatedTo(ChronoUnit.SECONDS);
        long elapsed = Math.max(1, Duration.between(start, now).getSeconds());
        long fullAfter = BATTERY_KWH.multiply(SECONDS_PER_HOUR).divide(powerKw, 0, RoundingMode.CEILING).longValueExact();
        long seconds = Math.min(elapsed, Math.min(fullAfter, MAX_BILLING_SECONDS));
        BigDecimal used = powerKw.multiply(BigDecimal.valueOf(seconds))
                .divide(SECONDS_PER_HOUR, 4, RoundingMode.HALF_UP).min(BATTERY_KWH).max(METER_TICK_KWH);
        StopReason reason = StopReason.USER;
        if (seconds == fullAfter) {
            reason = StopReason.FULL;
        } else if (seconds == MAX_BILLING_SECONDS) {
            reason = StopReason.TIMEOUT;
        }

        OrderEndDTO reading = new OrderEndDTO();
        reading.setEndTime(start.plusSeconds(seconds));
        reading.setEndMeterKwh(startMeterKwh.add(used));
        reading.setStopReason(reason.getCode());
        return reading;
    }
}
