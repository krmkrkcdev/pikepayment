package io.pikepayment.ledger;

import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "ledger.balance-slots=1")
class LedgerConcurrencySingleSlotIT extends LedgerConcurrencyTests {
}
