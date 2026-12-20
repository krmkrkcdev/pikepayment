package io.pikepayment.payment.provider;

import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.store.Operation;
import java.util.Optional;
import java.util.UUID;

public interface Provider {

    /** Never throws for a communication problem: that is the {@link Outcome.Unknown} outcome. */
    Outcome send(Operation operation);

    /**
     * Asks what happened to an operation.
     *
     * @return empty if the provider has no record of it (yet)
     */
    Optional<Outcome> find(UUID operationId);
}
