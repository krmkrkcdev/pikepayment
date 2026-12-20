package io.pikepayment.ledger.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionGuardTest {

    @Test
    void productionRefusesPasswordsFromTheRepository() {
        MockEnvironment environment = new MockEnvironment().withProperty("spring.datasource.password", "ledger_app")
                .withProperty("spring.flyway.password", "x");
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
        environment.setActiveProfiles("prod");
        assertThatThrownBy(() -> new ProductionGuard().postProcessEnvironment(environment, null)).hasMessageContaining("spring.datasource.password");
        environment.setProperty("spring.datasource.password", "a-real-secret");
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }
}
