package io.pikepayment.payment.store;

import java.util.UUID;

public record Merchant(UUID id, String name, int commissionBps, long commissionFixed) {
}
