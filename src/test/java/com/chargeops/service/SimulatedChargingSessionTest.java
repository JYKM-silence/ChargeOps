package com.chargeops.service;

import com.chargeops.controller.user.SimulatedChargingController;
import com.chargeops.entity.SimulatedChargingSession;
import com.chargeops.enumeration.StopReason;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class SimulatedChargingSessionTest {

    private final LocalDateTime start = LocalDateTime.of(2026, 11, 24, 9, 45, 0);
    private final SimulatedChargingSession fastCharger =
            new SimulatedChargingSession(2, start, new BigDecimal("123.4500"), new BigDecimal("120"));

    @Test
    void immediateStopRecordsOneSecondAtTheDevicePower() {
        var reading = fastCharger.stopAt(start.plusNanos(100));
        assertThat(reading.getEndTime()).isEqualTo(start.plusSeconds(1));
        assertThat(reading.getEndMeterKwh()).isEqualByComparingTo("123.4833");
        assertThat(reading.getStopReason()).isEqualTo(StopReason.USER.getCode());
    }

    @Test
    void fullBatteryEndsTheMeteredTariffWindowEvenWhenStopArrivesTheNextDay() {
        var reading = fastCharger.stopAt(start.plusDays(1));
        assertThat(reading.getEndTime()).isEqualTo(start.plusMinutes(30));
        assertThat(reading.getEndMeterKwh()).isEqualByComparingTo("183.4500");
        assertThat(reading.getStopReason()).isEqualTo(StopReason.FULL.getCode());
    }

    @Test
    void simulatedDeviceIsOptIn() {
        new ApplicationContextRunner()
                .withUserConfiguration(SimulatedChargingService.class, SimulatedChargingController.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(SimulatedChargingService.class);
                    assertThat(context).doesNotHaveBean(SimulatedChargingController.class);
                });
    }
}
