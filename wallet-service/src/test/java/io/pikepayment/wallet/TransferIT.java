package io.pikepayment.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

class TransferIT extends WalletTest {

    private MockHttpServletResponse transfer(Person from, String key, Person to, long amount) throws Exception {
        return send(from, key, Map.of("toEmail", to.email(), "amount", amount, "note", "dinner"), "/api/transfers");
    }

    @Test
    void aTransferMovesMoneyFromOneWalletToAnother() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 10_000);

        var response = transfer(ayse, "t-1", mehmet, 2_500);
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(read(response).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(balance(ayse)).isEqualTo(7_500);
        assertThat(balance(mehmet)).isEqualTo(2_500);

        JsonNode movements = read(fetch(mehmet, "/api/wallet/movements"));
        assertThat(movements).hasSize(1);
        assertThat(movements.get(0).get("amount").asLong()).isEqualTo(2_500);
        assertThat(movements.get(0).get("counterparty").get("name").asString()).isEqualTo("Ayse");
        assertThat(movements.get(0).get("note").asString()).isEqualTo("dinner");
        JsonNode sent = read(fetch(ayse, "/api/requests")).get(0);
        assertThat(sent.get("direction").asString()).isEqualTo("OUT");
        assertThat(sent.get("counterparty").get("name").asString()).isEqualTo("Mehmet");
        assertThat(read(fetch(mehmet, "/api/requests")).get(0).get("direction").asString()).isEqualTo("IN");
    }

    @Test
    void theSameRequestTwiceIsOneTransfer() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 10_000);

        var first = transfer(ayse, "double-click", mehmet, 2_500);
        var second = transfer(ayse, "double-click", mehmet, 2_500);
        assertThat(second.getStatus()).isEqualTo(201);
        assertThat(second.getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(read(second).get("id")).isEqualTo(read(first).get("id"));
        assertThat(ledger.entries("transfer:")).isEqualTo(1);
        assertThat(balance(ayse)).isEqualTo(7_500);

        var other = transfer(ayse, "double-click", mehmet, 9_000);
        assertThat(other.getStatus()).isEqualTo(422);
        assertThat(read(other).get("code").asString()).isEqualTo("key_reused");
    }

    @Test
    void sixteenCopiesAtOnceAreStillOneTransfer() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 10_000);

        int threads = 16;
        CyclicBarrier start = new CyclicBarrier(threads);
        List<Callable<String>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            calls.add(() -> {
                start.await();
                return read(transfer(ayse, "same-key", mehmet, 1_000)).get("id").asString();
            });
        }
        List<String> ids = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (Future<String> f : pool.invokeAll(calls)) {
                ids.add(f.get());
            }
        }
        assertThat(ids).containsOnly(ids.getFirst());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM money_request WHERE user_id = ?", Integer.class, ayse.id())).isEqualTo(1);
        assertThat(ledger.entries("transfer:")).isEqualTo(1);
        assertThat(balance(ayse)).isEqualTo(9_000);
    }

    @Test
    void aWalletWithoutTheMoneyRefusesTheTransfer() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 1_000);

        var response = transfer(ayse, "too-much", mehmet, 1_001);
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(read(response).get("status").asString()).isEqualTo("FAILED");
        assertThat(read(response).get("reason").asString()).isEqualTo("insufficient_balance");
        assertThat(balance(ayse)).isEqualTo(1_000);
        assertThat(balance(mehmet)).isZero();
    }

    @Test
    void aLostAnswerIsAskedAgainWithTheSameIdAndMovesTheMoneyOnce() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 10_000);
        ledger.mode = FakeLedger.Mode.LOSE_ANSWER;

        var response = transfer(ayse, "lost-answer", mehmet, 2_500);
        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(read(response).get("status").asString()).isEqualTo("PENDING");
        String id = read(response).get("id").asString();

        // Still lost: the retry waits longer each time.
        clock.advance(Duration.ofSeconds(1));
        assertThat(retries.runOnce()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(1));
        assertThat(retries.runOnce()).isZero();

        ledger.mode = FakeLedger.Mode.ANSWER;
        clock.advance(Duration.ofSeconds(1));
        assertThat(retries.runOnce()).isEqualTo(1);
        assertThat(read(fetch(ayse, "/api/requests/" + id)).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(ledger.entries("transfer:")).isEqualTo(1);
        assertThat(ledger.calls).isEqualTo(3);
        assertThat(balance(ayse)).isEqualTo(7_500);
        assertThat(balance(mehmet)).isEqualTo(2_500);
    }

    @Test
    void aLostRequestIsSentAgainAndMovesTheMoneyOnce() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 10_000);
        ledger.mode = FakeLedger.Mode.LOSE_REQUEST;

        String id = read(transfer(ayse, "lost-request", mehmet, 2_500)).get("id").asString();
        assertThat(ledger.entries("transfer:")).isZero();

        ledger.mode = FakeLedger.Mode.ANSWER;
        clock.advance(Duration.ofSeconds(1));
        retries.runOnce();
        assertThat(read(fetch(mehmet, "/api/requests/" + id)).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(balance(mehmet)).isEqualTo(2_500);
        // A retry after the decision changes nothing.
        clock.advance(Duration.ofMinutes(5));
        assertThat(retries.runOnce()).isZero();
    }

    @Test
    void requestsThatMakeNoSenseAreRefused() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        assertThat(read(transfer(ayse, "self", ayse, 100)).get("code").asString()).isEqualTo("bad_request");
        var unknown = send(ayse, "unknown", Map.of("toEmail", "nobody@example.com", "amount", 100), "/api/transfers");
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(transfer(ayse, null, mehmet, 100).getStatus()).isEqualTo(400);
        assertThat(transfer(ayse, "zero", mehmet, 0).getStatus()).isEqualTo(400);
        assertThat(transfer(ayse, "huge", mehmet, 5_000_001).getStatus()).isEqualTo(400);
        assertThat(transfer(null, "no-session", mehmet, 100).getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM money_request WHERE user_id = ?", Integer.class, ayse.id())).isZero();
    }

    @Test
    void aRequestIsVisibleOnlyToItsTwoSides() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        Person zeynep = signUp("Zeynep");
        ledger.give(ayse.id(), 1_000);
        String id = read(transfer(ayse, "private", mehmet, 100)).get("id").asString();
        assertThat(fetch(mehmet, "/api/requests/" + id).getStatus()).isEqualTo(200);
        assertThat(fetch(zeynep, "/api/requests/" + id).getStatus()).isEqualTo(404);
        assertThat(fetch(zeynep, "/api/requests/" + UUID.randomUUID()).getStatus()).isEqualTo(404);
        assertThat(read(fetch(zeynep, "/api/requests"))).isEmpty();
        assertThat(read(fetch(zeynep, "/api/people?email=" + mehmet.email())).get("name").asString()).isEqualTo("Mehmet");
    }

    @Test
    void whenTheLedgerIsDownTheBalanceIsUnavailableNotZero() throws Exception {
        Person ayse = signUp("Ayse");
        ledger.give(ayse.id(), 1_000);
        ledger.mode = FakeLedger.Mode.DOWN;
        var response = fetch(ayse, "/api/wallet");
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(read(response).get("code").asString()).isEqualTo("ledger_unavailable");
        assertThat(fetch(ayse, "/api/wallet/movements").getStatus()).isEqualTo(503);
    }

    @Test
    void theHistoryShowsTheBalanceAfterEveryMovement() throws Exception {
        Person ayse = signUp("Ayse");
        Person mehmet = signUp("Mehmet");
        ledger.give(ayse.id(), 5_000);
        transfer(ayse, "h-1", mehmet, 1_000);
        transfer(mehmet, "h-2", ayse, 300);
        JsonNode movements = read(fetch(ayse, "/api/wallet/movements"));
        List<org.assertj.core.groups.Tuple> rows = new ArrayList<>();
        movements.forEach(m -> rows.add(tuple(m.get("kind").asString(), m.get("amount").asLong(), m.get("balanceAfter").asLong())));
        assertThat(rows).containsExactly(tuple("TRANSFER", 300L, 4_300L), tuple("TRANSFER", -1_000L, 4_000L), tuple("TOP_UP", 5_000L, 5_000L));
    }
}
