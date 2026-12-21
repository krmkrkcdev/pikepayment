package io.pikepayment.payment;

import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.Refund;
import io.pikepayment.payment.webhook.Webhooks;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Decides which states a merchant hears about. Must be called in the transaction that reached the state. */
@Component
public class Announcements {

    private final Webhooks webhooks;
    private final JsonMapper json;

    public Announcements(Webhooks webhooks, JsonMapper json) {
        this.webhooks = webhooks;
        this.json = json;
    }

    public void payment(Payment p) {
        String type = switch (p.status()) {
            case AUTHORIZED -> "payment.authorized";
            case COMPLETED -> "payment.captured";
            case DECLINED, FAILED -> "payment.failed";
            case VOIDED -> "payment.voided";
            default -> null;
        };
        if (type != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("paymentId", p.id());
            data.put("status", p.status());
            data.put("amount", p.amount());
            data.put("currency", p.currency());
            webhooks.announce(p.merchantId(), type, json.writeValueAsString(Map.of("type", type, "data", data)));
        }
    }

    public void refund(Payment p, Refund r) {
        String type = switch (r.status()) {
            case COMPLETED -> "refund.succeeded";
            case REJECTED, FAILED -> "refund.failed";
            default -> null;
        };
        if (type != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("refundId", r.id());
            data.put("paymentId", p.id());
            data.put("status", r.status());
            data.put("amount", r.amount());
            data.put("currency", p.currency());
            webhooks.announce(p.merchantId(), type, json.writeValueAsString(Map.of("type", type, "data", data)));
        }
    }
}
