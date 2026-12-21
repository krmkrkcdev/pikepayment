package io.pikepayment.payment;

import io.pikepayment.payment.domain.OperationType;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.provider.Provider;
import io.pikepayment.payment.store.Operation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** A provider whose answers are chosen by the test, and which remembers everything that was sent to it. */
class ScriptedProvider implements Provider {

    final List<Operation> sent = new CopyOnWriteArrayList<>();
    final Map<UUID, Outcome> books = new ConcurrentHashMap<>();
    volatile Function<Operation, Outcome> onSend;
    volatile boolean reachable;

    ScriptedProvider() {
        reset();
    }

    void reset() {
        sent.clear();
        books.clear();
        reachable = true;
        onSend = this::approve;
    }

    Outcome approve(Operation operation) {
        Outcome approved = new Outcome.Approved(UUID.randomUUID(), Instant.now());
        books.put(operation.id(), approved);
        return approved;
    }

    long sent(OperationType type) {
        return sent.stream().filter(o -> o.type() == type).count();
    }

    Operation last() {
        return sent.getLast();
    }

    @Override
    public Outcome send(Operation operation) {
        sent.add(operation);
        return onSend.apply(operation);
    }

    @Override
    public Optional<Outcome> find(UUID operationId) {
        return reachable ? Optional.ofNullable(books.get(operationId)) : Optional.of(new Outcome.Unknown("down"));
    }
}
