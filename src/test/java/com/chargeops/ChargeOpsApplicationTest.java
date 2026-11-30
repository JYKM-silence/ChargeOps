package com.chargeops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.springframework.boot.SpringApplication;

import java.time.ZoneId;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

@ResourceLock(Resources.TIME_ZONE)
class ChargeOpsApplicationTest {

    @Test
    void applicationUsesShanghaiBusinessTimeEvenOnUtcHosts() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        String[] args = {};
        try (var spring = mockStatic(SpringApplication.class)) {
            spring.when(() -> SpringApplication.run(ChargeOpsApplication.class, args))
                    .thenAnswer(invocation -> {
                        assertThat(ZoneId.systemDefault()).isEqualTo(ZoneId.of("Asia/Shanghai"));
                        return null;
                    });

            ChargeOpsApplication.main(args);
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
