package io.pikepayment.payment.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionGuardTest {

    private final MockEnvironment environment = new MockEnvironment()
            .withProperty("payment.admin-token", "dev-admin-token").withProperty("payment.provider.callback-secret", "x1")
            .withProperty("spring.datasource.password", "x2").withProperty("payment.webhook.encryption-key", "x4").withProperty("spring.flyway.password", "x3");

    @Test
    void productionRefusesSecretsFromTheRepository() {
        environment.setActiveProfiles("prod");
        assertThatThrownBy(() -> new ProductionGuard().postProcessEnvironment(environment, null)).hasMessageContaining("payment.admin-token");
        environment.setProperty("payment.admin-token", "a-real-secret");
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }

    @Test
    void otherProfilesMayUseThem() {
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }
}
