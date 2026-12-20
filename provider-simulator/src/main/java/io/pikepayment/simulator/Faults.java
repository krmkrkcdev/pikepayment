package io.pikepayment.simulator;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Component;

/**
 * Chooses the fault of a call. A card token such as {@code tok_capture_lost_response} asks for one fault in
 * one step, which makes tests repeatable. Other tokens get random faults at the configured rates.
 */
@Component
public class Faults {

    /** @param percent share of calls per fault; the rest of the calls succeed */
    public record Plan(Map<Fault, Integer> percent, long latencyMillis) {

        public Plan {
            percent = percent == null ? Map.of() : Map.copyOf(percent);
            if (percent.values().stream().anyMatch(p -> p < 0) || percent.values().stream().mapToInt(p -> p).sum() > 100) {
                throw new IllegalArgumentException("fault percentages must be within 0..100 in total");
            }
        }
    }

    private volatile Plan plan = new Plan(Map.of(), 0);

    public void use(Plan newPlan) {
        plan = newPlan;
    }

    public Plan plan() {
        return plan;
    }

    public Fault choose(OperationType type, String cardToken) {
        String prefix = "tok_" + type.name().toLowerCase(Locale.ROOT) + "_";
        if (cardToken != null && cardToken.startsWith(prefix)) {
            return Fault.valueOf(cardToken.substring(prefix.length()).toUpperCase(Locale.ROOT));
        }
        int dice = ThreadLocalRandom.current().nextInt(100);
        for (Map.Entry<Fault, Integer> e : plan.percent().entrySet()) {
            dice -= e.getValue();
            if (dice < 0) {
                return e.getKey();
            }
        }
        return Fault.NONE;
    }
}
