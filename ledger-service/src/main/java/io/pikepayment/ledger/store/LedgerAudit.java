package io.pikepayment.ledger.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Recomputes the books from the raw lines. Used by tests, the chaos run and operators. */
@Repository
public class LedgerAudit {

    /**
     * @param unbalancedEntries entries whose debits and credits differ in some currency
     * @param driftedAccounts   accounts whose stored balance differs from the sum of their lines
     * @param negativeAccounts  merchant accounts below zero
     */
    public record Result(long entries, long unbalancedEntries, long driftedAccounts, long negativeAccounts) {

        public boolean clean() {
            return unbalancedEntries == 0 && driftedAccounts == 0 && negativeAccounts == 0;
        }
    }

    private final JdbcTemplate jdbc;

    public LedgerAudit(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A single statement, so all four numbers come from the same snapshot. */
    public Result run() {
        return jdbc.queryForObject("""
                WITH derived AS (
                    SELECT a.id, a.type, coalesce(sum(CASE
                        WHEN (p.direction = 'D') = (a.type IN ('PROVIDER_RECEIVABLE', 'PLATFORM_BANK'))
                        THEN p.amount ELSE -p.amount END) FILTER (WHERE p.entry_id IS NOT NULL), 0) AS balance
                    FROM account a LEFT JOIN posting p ON p.account_id = a.id GROUP BY a.id
                ), stored AS (
                    SELECT account_id, sum(balance) AS balance FROM account_balance GROUP BY account_id
                )
                SELECT (SELECT count(*) FROM journal_entry),
                       (SELECT count(*) FROM (SELECT entry_id FROM posting GROUP BY entry_id, currency
                            HAVING sum(CASE direction WHEN 'D' THEN amount ELSE -amount END) <> 0) u),
                       (SELECT count(*) FROM derived d LEFT JOIN stored s ON s.account_id = d.id
                            WHERE d.balance <> coalesce(s.balance, 0)),
                       (SELECT count(*) FROM derived WHERE type IN ('MERCHANT_PAYABLE', 'REFUND_RESERVE', 'WALLET') AND balance < 0)""",
                (rs, n) -> new Result(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
    }
}
