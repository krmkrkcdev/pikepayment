package io.pikepayment.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CommissionTest {

    @Test
    void percentagePlusFixedPartRoundedHalfUp() {
        assertThat(Commission.of(10_000, 250, 25)).isEqualTo(275);
        assertThat(Commission.of(50, 100, 0)).isEqualTo(1); // 0.5 rounds up
        assertThat(Commission.of(49, 100, 0)).isZero();      // 0.49 rounds down
    }

    @Test
    void neverMoreThanThePayment() {
        assertThat(Commission.of(10, 250, 25)).isEqualTo(10);
    }

    @Test
    void threeThirdsGiveBackTheWholeCommission() {
        assertThat(Commission.returnedWith(3_333, 10_000, 100, 0, 0)).isEqualTo(33);
        assertThat(Commission.returnedWith(3_333, 10_000, 100, 3_333, 33)).isEqualTo(34);
        assertThat(Commission.returnedWith(3_334, 10_000, 100, 6_666, 67)).isEqualTo(33);
    }

    @Test
    void aRefundMustFit() {
        assertThat(Commission.returnedWith(100, 100, 5, 0, 0)).isEqualTo(5);
        assertThatThrownBy(() -> Commission.returnedWith(101, 100, 5, 0, 0)).hasMessageContaining("does not fit");
        assertThatThrownBy(() -> Commission.returnedWith(61, 100, 5, 40, 2)).hasMessageContaining("does not fit into 60");
        assertThatThrownBy(() -> Commission.returnedWith(0, 100, 5, 0, 0)).hasMessageContaining("does not fit");
    }

    /** Property: however a payment is split into refunds, the returned parts sum to exactly the commission. */
    @Test
    void anySplitOfAFullRefundReturnsExactlyTheCommission() {
        long seed = Long.getLong("property.seed", new Random().nextLong());
        Random random = new Random(seed);
        for (int run = 0; run < 20_000; run++) {
            long amount = 1 + random.nextLong(100_000);
            long commission = Commission.of(amount, random.nextInt(10_001), random.nextInt(500));
            long refunded = 0;
            long returned = 0;
            List<Long> parts = new ArrayList<>();
            while (refunded < amount) {
                long part = Math.min(amount - refunded, 1 + random.nextLong(amount));
                long share = Commission.returnedWith(part, amount, commission, refunded, returned);
                assertThat(share).as("seed %d", seed).isBetween(0L, part);
                refunded += part;
                returned += share;
                parts.add(part);
            }
            assertThat(returned).as("seed %d, amount %d, parts %s", seed, amount, parts).isEqualTo(commission);
        }
    }
}
