package io.pikepayment.ledger;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param balanceSlots number of rows that share the balance of one account. 1 means a single row,
 *                     which every transaction on the account has to lock.
 */
@ConfigurationProperties("ledger")
public record LedgerProperties(@DefaultValue("16") int balanceSlots) {

    public LedgerProperties {
        if (balanceSlots < 1 || balanceSlots > 256) {
            throw new IllegalArgumentException("ledger.balance-slots must be within 1..256");
        }
    }
}
