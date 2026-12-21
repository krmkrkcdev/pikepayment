package io.pikepayment.ledger.domain;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Identity of an account. Two accounts with the same type, owner and currency are the same account.
 *
 * @param merchantId the owner: a merchant, or the user of a {@link AccountType#WALLET}; null for the platform's own accounts
 */
public record Account(AccountType type, UUID merchantId, Currency currency) {

    public Account {
        if (type.perMerchant() != (merchantId != null)) {
            throw new IllegalArgumentException(type + (type.perMerchant() ? " needs" : " cannot have") + " a merchant");
        }
    }

    public static Account platform(AccountType type, Currency currency) {
        return new Account(type, null, currency);
    }

    public static Account merchant(AccountType type, UUID merchantId, Currency currency) {
        return new Account(type, merchantId, currency);
    }

    public static Account wallet(UUID userId, Currency currency) {
        return new Account(AccountType.WALLET, userId, currency);
    }

    public String code() {
        return type + (merchantId == null ? "" : ":" + merchantId) + ":" + currency;
    }

    public UUID id() {
        return UUID.nameUUIDFromBytes(code().getBytes(StandardCharsets.UTF_8));
    }
}
