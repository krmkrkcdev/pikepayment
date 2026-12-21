package io.pikepayment.wallet.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionGuardTest {

    private final MockEnvironment environment = new MockEnvironment()
            .withProperty("spring.datasource.password", "wallet_app").withProperty("spring.flyway.password", "x1")
            .withProperty("wallet.session.secure-cookie", "true");

    @Test
    void outsideProductionNothingIsChecked() {
        environment.setProperty("wallet.session.secure-cookie", "false");
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }

    @Test
    void productionRefusesPasswordsFromTheRepository() {
        environment.setActiveProfiles("prod");
        assertThatThrownBy(() -> new ProductionGuard().postProcessEnvironment(environment, null)).hasMessageContaining("spring.datasource.password");
        environment.setProperty("spring.datasource.password", "a-real-secret");
        assertThatCode(() -> new ProductionGuard().postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }

    @Test
    void productionRefusesACookieThatTravelsOverHttp() {
        environment.setActiveProfiles("prod");
        environment.setProperty("spring.datasource.password", "a-real-secret");
        environment.setProperty("wallet.session.secure-cookie", "false");
        assertThatThrownBy(() -> new ProductionGuard().postProcessEnvironment(environment, null)).hasMessageContaining("cookie");
    }
}
