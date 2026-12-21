package io.pikepayment.payment;

import java.time.Clock;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PaymentServiceApplication {

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("migrate")) {
            migrate(System.getenv());
        } else {
            SpringApplication.run(PaymentServiceApplication.class, args);
        }
    }

    /** A separate step in Kubernetes, so that the running service never holds the password that may change tables. */
    private static void migrate(Map<String, String> env) {
        Flyway.configure().dataSource(env.get("PAYMENTS_DB_URL"), env.get("PAYMENTS_DB_OWNER"), env.get("PAYMENTS_DB_OWNER_PASSWORD")).load().migrate();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
