package io.pikepayment.payment.demo;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.Refunds;
import io.pikepayment.payment.api.PaymentController.PaymentView;
import io.pikepayment.payment.api.RefundController.RefundView;
import io.pikepayment.payment.demo.ProviderBooksReader.Movement;
import io.pikepayment.payment.ledger.LedgerClient;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.Operation;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.PaymentStore.OperationTrace;
import io.pikepayment.payment.store.PaymentStore.Transition;
import io.pikepayment.payment.store.Refund;
import io.pikepayment.payment.store.RefundStore;
import io.pikepayment.payment.security.Hashes;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * A page that follows one payment through the system, and the endpoints behind it. They need no login, so they
 * exist only when {@code payment.demo.enabled} is set, and the production profile refuses to start with it.
 * They use the same use cases as the public API, with a merchant of their own.
 */
@RestController
@RequestMapping("/demo")
@ConditionalOnBooleanProperty("payment.demo.enabled")
public class DemoController {

    private static final Logger log = LoggerFactory.getLogger(DemoController.class);
    static final long AMOUNT = 10_000;
    static final long REFUND = 4_000;

    public record ScenarioView(String name, String cardToken, String description) {
    }

    public record NewDemoPayment(@NotNull Scenario scenario) {
    }

    public record Started(UUID id) {
    }

    /**
     * Everything that is known about one payment, from three separate books.
     *
     * @param ledger   null if the ledger did not answer
     * @param provider null if the provider did not answer
     */
    public record Journey(PaymentView payment, String cardToken, List<Transition> transitions, List<OperationTrace> operations,
                          List<RefundView> refunds, List<LedgerClient.Entry> ledger, List<Movement> provider,
                          boolean settled, List<Checks.Check> checks, Instant readAt) {
    }

    private final Payments payments;
    private final Refunds refunds;
    private final PaymentStore store;
    private final RefundStore refundStore;
    private final LedgerClient ledger;
    private final ProviderBooksReader providerBooks;
    private final JsonMapper json;
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();
    private volatile Merchant merchant;
    /** Merchants whose payments the page may show besides its own, such as the wallet's top-ups. */
    private final Set<UUID> visibleMerchants;

    public DemoController(Payments payments, Refunds refunds, PaymentStore store, RefundStore refundStore, LedgerClient ledger,
                          ProviderBooksReader providerBooks, JsonMapper json,
                          @Value("${payment.demo.visible-merchants:}") String visibleMerchants) {
        this.visibleMerchants = Arrays.stream(visibleMerchants.split(",")).map(String::strip).filter(s -> !s.isEmpty())
                .map(UUID::fromString).collect(Collectors.toUnmodifiableSet());
        this.payments = payments;
        this.refunds = refunds;
        this.store = store;
        this.refundStore = refundStore;
        this.ledger = ledger;
        this.providerBooks = providerBooks;
        this.json = json;
    }

    @GetMapping(produces = MediaType.TEXT_HTML_VALUE)
    public String page() throws IOException {
        return new ClassPathResource("demo/journey.html").getContentAsString(StandardCharsets.UTF_8);
    }

    @GetMapping("/scenarios")
    public List<ScenarioView> scenarios() {
        return Arrays.stream(Scenario.values()).map(s -> new ScenarioView(s.name(), s.cardToken(), s.description())).toList();
    }

    /**
     * Starts a payment and answers at once with its id, so that the page can watch the steps that wait for the
     * provider. The payment itself runs exactly as a merchant's would.
     */
    @PostMapping("/payments")
    public ResponseEntity<Started> start(@Valid @RequestBody NewDemoPayment request) throws InterruptedException {
        Merchant demo = merchant();
        String key = "demo-" + UUID.randomUUID();
        Payments.NewPayment payment = new Payments.NewPayment(AMOUNT, "TRY", request.scenario().cardToken(), true);
        background.submit(() -> {
            try {
                payments.create(demo, key, payment, p -> json.writeValueAsString(PaymentView.of(p)));
            } catch (RuntimeException e) {
                log.warn("demo payment failed", e);
            }
        });
        for (int i = 0; i < 250; i++) {
            try {
                return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Started(store.key(demo.id(), key).resourceId()));
            } catch (EmptyResultDataAccessException notYet) {
                Thread.sleep(Duration.ofMillis(20));
            }
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
    }

    @PostMapping("/payments/{id}/refunds")
    public ResponseEntity<String> refund(@PathVariable UUID id) {
        Payments.Answer answer = refunds.create(merchant(), id, "demo-" + UUID.randomUUID(), REFUND,
                r -> json.writeValueAsString(RefundView.of(r)));
        return ResponseEntity.status(answer.status()).contentType(MediaType.APPLICATION_JSON).body(answer.body());
    }

    @GetMapping("/payments/{id}")
    public Journey journey(@PathVariable UUID id) {
        Payment payment = store.payment(id).filter(p -> p.merchantId().equals(merchant().id()) || visibleMerchants.contains(p.merchantId()))
                .orElseThrow(Payments.NotFoundException::new);
        List<OperationTrace> operations = store.operationsOf(id);
        List<Refund> paymentRefunds = refundStore.ofPayment(id);
        List<LedgerClient.Entry> entries = ledger.entries(id).orElse(null);
        List<Movement> movements = providerBooks.movementsOf(id).orElse(null);
        boolean open = operations.stream().anyMatch(o -> o.status().equals(Operation.Status.PLANNED.name())
                || o.status().equals(Operation.Status.IN_FLIGHT.name()));
        boolean settled = Checks.settled(payment, paymentRefunds, open);
        return new Journey(PaymentView.of(payment), payment.cardToken(), store.transitions(id), operations,
                paymentRefunds.stream().map(RefundView::of).toList(), entries, movements, settled,
                Checks.of(payment, paymentRefunds, entries, movements, settled), Instant.now());
    }

    /** One merchant for every demo payment, made on first use; its API key is thrown away because the page never needs it. */
    private Merchant merchant() {
        Merchant demo = merchant;
        if (demo == null) {
            synchronized (this) {
                if (merchant == null) {
                    Merchant created = new Merchant(UUID.randomUUID(), "Journey demo", 250, 25);
                    store.insertMerchant(created, Hashes.sha256("unused-" + UUID.randomUUID()), null, null);
                    merchant = created;
                }
                demo = merchant;
            }
        }
        return demo;
    }
}
