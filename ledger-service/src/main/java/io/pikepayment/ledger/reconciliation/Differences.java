package io.pikepayment.ledger.reconciliation;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Where the provider's file and the ledger disagree. */
@Repository
public class Differences {

    public enum Kind {
        /** The provider moved money that we know nothing about. This is also how a customer charged twice would show up. */
        MISSING_IN_LEDGER,
        /** We booked money that the provider does not report. */
        MISSING_AT_PROVIDER,
        AMOUNT_MISMATCH, CURRENCY_MISMATCH,
        /** The provider reports the same operation more than once. */
        DUPLICATE_AT_PROVIDER
    }

    public record Difference(Kind kind, String reference) {
    }

    private final JdbcTemplate jdbc;

    public Differences(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One statement: the database joins a million rows faster than any loop could ask for them one by one. */
    int find(LocalDate day) {
        jdbc.execute("ANALYZE settlement_line");
        return jdbc.update("""
                WITH provider AS MATERIALIZED (
                    SELECT reference, count(*) AS times, min(amount) AS amount, min(currency) AS currency
                    FROM settlement_line WHERE file_date = ? GROUP BY reference
                ), receivable AS (
                    SELECT id FROM account WHERE type = 'PROVIDER_RECEIVABLE'
                ), compared AS MATERIALIZED (
                    SELECT s.reference, s.times, s.amount, s.currency, p.amount AS booked_amount, p.currency AS booked_currency
                    FROM provider s
                    LEFT JOIN journal_entry e ON e.reference = s.reference
                    LEFT JOIN posting p ON p.entry_id = e.id AND p.account_id IN (SELECT id FROM receivable)
                )
                INSERT INTO reconciliation_difference
                    (file_date, kind, reference, ledger_amount, ledger_currency, provider_amount, provider_currency)
                SELECT ?::date, kind, reference, booked_amount, booked_currency, amount, currency FROM (
                    SELECT 'MISSING_IN_LEDGER' AS kind, reference, booked_amount, booked_currency, amount, currency
                    FROM compared WHERE booked_amount IS NULL
                    UNION ALL
                    SELECT 'AMOUNT_MISMATCH', reference, booked_amount, booked_currency, amount, currency
                    FROM compared WHERE booked_amount <> amount
                    UNION ALL
                    SELECT 'CURRENCY_MISMATCH', reference, booked_amount, booked_currency, amount, currency
                    FROM compared WHERE booked_currency <> currency
                    UNION ALL
                    SELECT 'DUPLICATE_AT_PROVIDER', reference, booked_amount, booked_currency, amount, currency
                    FROM compared WHERE times > 1
                    UNION ALL
                    SELECT 'MISSING_AT_PROVIDER', e.reference, p.amount, p.currency, NULL, NULL
                    FROM journal_entry e JOIN posting p ON p.entry_id = e.id AND p.account_id IN (SELECT id FROM receivable)
                    WHERE e.processed_at >= ? AND e.processed_at < ? AND e.kind IN ('CAPTURE', 'REFUND')
                      AND NOT EXISTS (SELECT 1 FROM provider s WHERE s.reference = e.reference)
                ) d""", day, day, startOf(day), startOf(day.plusDays(1)));
    }

    public List<Difference> of(LocalDate day) {
        return jdbc.query("SELECT kind, reference FROM reconciliation_difference WHERE file_date = ? ORDER BY kind, reference",
                (rs, n) -> new Difference(Kind.valueOf(rs.getString(1)), rs.getString(2)), day);
    }

    /** Days are UTC days, as in the provider's file. */
    private static OffsetDateTime startOf(LocalDate day) {
        return day.atStartOfDay().atOffset(ZoneOffset.UTC);
    }
}
