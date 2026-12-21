package io.pikepayment.wallet.security;

import java.util.List;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/** Refuses to start the {@code prod} profile with a secret from this repository or a cookie that travels over HTTP. */
public class ProductionGuard implements EnvironmentPostProcessor, Ordered {

    private static final List<String> SECRETS = List.of("spring.datasource.password", "spring.flyway.password");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        if (!environment.getProperty("wallet.session.secure-cookie", Boolean.class, false)) {
            throw new IllegalStateException("refusing to start in production with a session cookie that is also sent over HTTP");
        }
        boolean migrates = environment.getProperty("spring.flyway.enabled", Boolean.class, true);
        List<String> unsafe = SECRETS.stream().filter(name -> migrates || !name.startsWith("spring.flyway.")).filter(name -> {
            String value = environment.getProperty(name, "");
            return value.isBlank() || value.startsWith("dev-") || value.equals("wallet_app") || value.equals("wallet_owner");
        }).toList();
        if (!unsafe.isEmpty()) {
            throw new IllegalStateException("refusing to start in production with default secrets: " + unsafe);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
