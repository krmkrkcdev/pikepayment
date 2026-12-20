package io.pikepayment.ledger;

import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "ledger.balance-slots=16")
class LedgerConcurrencyManySlotsIT extends LedgerConcurrencyTests {
}
