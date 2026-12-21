package io.pikepayment.payment.security;

import java.util.List;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/** Refuses to start the {@code prod} profile with a secret from this repository. Runs before any bean exists. */
public class ProductionGuard implements EnvironmentPostProcessor, Ordered {

    private static final List<String> SECRETS = List.of("payment.admin-token", "payment.provider.callback-secret", "payment.webhook.encryption-key",
            "spring.datasource.password", "spring.flyway.password");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        boolean migrates = environment.getProperty("spring.flyway.enabled", Boolean.class, true);
        List<String> unsafe = SECRETS.stream().filter(name -> migrates || !name.startsWith("spring.flyway.")).filter(name -> {
            String value = environment.getProperty(name, "");
            return value.isBlank() || value.startsWith("dev-") || value.equals("payments_app") || value.equals("payments_owner");
        }).toList();
        if (environment.getProperty("payment.demo.enabled", Boolean.class, false)) {
            throw new IllegalStateException("refusing to start in production with the demo pages, which need no login");
        }
        if (!unsafe.isEmpty()) {
            throw new IllegalStateException("refusing to start in production with default secrets: " + unsafe);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
