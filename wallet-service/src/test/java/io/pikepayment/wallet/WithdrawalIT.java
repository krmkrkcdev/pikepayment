package io.pikepayment.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class WithdrawalIT extends WalletTest {

    private MockHttpServletResponse withdraw(Person who, String key, long amount) throws Exception {
        return send(who, key, Map.of("amount", amount), "/api/withdrawals");
    }

    @Test
    void aWithdrawalTakesMoneyOutOfTheWallet() throws Exception {
        Person ayse = signUp("Ayse");
        ledger.give(ayse.id(), 10_000);
        var response = withdraw(ayse, "w-1", 4_000);
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(read(response).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(balance(ayse)).isEqualTo(6_000);
        assertThat(read(fetch(ayse, "/api/wallet/movements")).get(0).get("kind").asString()).isEqualTo("WITHDRAWAL");
    }

    @Test
    void moreThanTheWalletHoldsIsRefused() throws Exception {
        Person ayse = signUp("Ayse");
        ledger.give(ayse.id(), 1_000);
        var response = withdraw(ayse, "w-1", 1_001);
        assertThat(read(response).get("reason").asString()).isEqualTo("insufficient_balance");
        assertThat(balance(ayse)).isEqualTo(1_000);
    }

    @Test
    void aLostAnswerIsAskedAgainAndTakesTheMoneyOnce() throws Exception {
        Person ayse = signUp("Ayse");
        ledger.give(ayse.id(), 10_000);
        ledger.mode = FakeLedger.Mode.LOSE_ANSWER;
        String id = read(withdraw(ayse, "w-1", 4_000)).get("id").asString();
        assertThat(withdraw(ayse, "w-1", 4_000).getHeader("Idempotent-Replayed")).isEqualTo("true");

        ledger.mode = FakeLedger.Mode.ANSWER;
        clock.advance(Duration.ofSeconds(1));
        retries.runOnce();
        assertThat(read(fetch(ayse, "/api/requests/" + id)).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(ledger.entries("withdrawal:")).isEqualTo(1);
        assertThat(balance(ayse)).isEqualTo(6_000);
    }
}
