package com.chargeops.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

class ProductionProfileTest {

    @Test
    void productionYamlLoadsSchedulingAndJwtSettings() throws Exception {
        var profiles = new YamlPropertySourceLoader().load(
                "production", new ClassPathResource("application-prod.yml"));

        assertThat(profiles).singleElement().satisfies(profile -> {
            assertThat(profile.getProperty("chargeops.scheduling.enabled")).isEqualTo(true);
            assertThat(profile.getProperty("chargeops.jwt.admin-secret-key")).isNotNull();
        });
    }
}
