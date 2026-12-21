package io.pikepayment.wallet.api;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.User;
import io.pikepayment.wallet.ledger.LedgerClient;
import io.pikepayment.wallet.money.MoneyRequest;
import io.pikepayment.wallet.money.MoneyRequests;
import io.pikepayment.wallet.money.RequestStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class WalletController {

    /** At most 50 000 TRY at a time, in kuruş. */
    static final long MAX_AMOUNT = 5_000_000;

    public record TransferRequest(@NotBlank @Size(max = 254) String toEmail, @Positive @Max(MAX_AMOUNT) long amount,
                                  @Size(max = 140) String note) {
    }

    /** The token pattern has no digits on purpose: a real card number cannot be entered here. */
    public record TopUpRequest(@Positive @Max(MAX_AMOUNT) long amount, @NotNull @Pattern(regexp = "tok_[a-z_]{1,60}") String cardToken) {
    }

    public record WithdrawalRequest(@Positive @Max(MAX_AMOUNT) long amount) {
    }

    /**
     * Synthetic test cards. Each token asks the provider simulator for one kind of trouble, so the screens can show
     * what the system does when a bank misbehaves.
     */
    public record Card(String token, String label) {
    }

    static final List<Card> CARDS = List.of(
            new Card("tok_test_card", "works"),
            new Card("tok_authorize_lost_response", "answer_lost"),
            new Card("tok_capture_lost_response", "capture_answer_lost"),
            new Card("tok_authorize_lost_request", "request_lost"),
            new Card("tok_authorize_decline", "declined"),
            new Card("tok_capture_decline", "capture_declined"));

    public record Balance(long balance, String currency) {
    }

    public record Person(String name, String email) {
    }

    /**
     * One line of the wallet's history. The amount and the balance come from the ledger; who was on the other side
     * comes from our request.
     */
    public record Movement(String kind, long amount, long balanceAfter, Instant at, UUID requestId, Person counterparty, String note) {
    }

    /** @param direction OUT if the user sent it, IN if it was sent to them */
    public record RequestView(UUID id, String type, String direction, String status, String reason, long amount, String currency,
                              Person counterparty, String note, Instant createdAt, Instant updatedAt, String cardToken, UUID paymentId) {
    }

    private final MoneyRequests requests;
    private final RequestStore store;
    private final Accounts accounts;
    private final LedgerClient ledger;
    private final String currency;
    private final String journeyUrl;

    public WalletController(MoneyRequests requests, RequestStore store, Accounts accounts, LedgerClient ledger, WalletProperties properties) {
        this.requests = requests;
        this.store = store;
        this.accounts = accounts;
        this.ledger = ledger;
        this.currency = properties.currency();
        this.journeyUrl = properties.journeyUrl();
    }

    @GetMapping("/wallet")
    public Balance balance(@RequestAttribute(WebSecurity.USER) User user) {
        return new Balance(ledger.balance(user.id(), currency).orElseThrow(ApiErrors.LedgerUnavailableException::new), currency);
    }

    @GetMapping("/wallet/movements")
    public List<Movement> movements(@RequestAttribute(WebSecurity.USER) User user, @RequestParam(defaultValue = "50") int limit) {
        List<LedgerClient.Movement> lines = ledger.history(user.id(), currency, Math.clamp(limit, 1, 200))
                .orElseThrow(ApiErrors.LedgerUnavailableException::new);
        Map<UUID, Person> people = new HashMap<>();
        return lines.stream().map(line -> {
            Optional<MoneyRequest> request = requestOf(line.reference());
            Person counterparty = request.filter(r -> r.type() == MoneyRequest.Type.TRANSFER)
                    .map(r -> r.userId().equals(user.id()) ? r.counterpartyId() : r.userId())
                    .map(id -> people.computeIfAbsent(id, this::person)).orElse(null);
            return new Movement(line.kind(), line.amount(), line.balanceAfter(), line.at(), request.map(MoneyRequest::id).orElse(null),
                    counterparty, request.map(MoneyRequest::note).orElse(null));
        }).toList();
    }

    @GetMapping("/requests")
    public List<RequestView> recent(@RequestAttribute(WebSecurity.USER) User user, @RequestParam(defaultValue = "20") int limit) {
        Map<UUID, Person> people = new HashMap<>();
        return store.recentOf(user.id(), Math.clamp(limit, 1, 100)).stream().map(r -> view(user, r, people)).toList();
    }

    @GetMapping("/requests/{id}")
    public RequestView request(@RequestAttribute(WebSecurity.USER) User user, @PathVariable UUID id) {
        return view(user, requests.get(user, id), new HashMap<>());
    }

    /** Lets the sender see whom they are about to pay before they pay. */
    @GetMapping("/people")
    public Person find(@RequestAttribute(WebSecurity.USER) User user, @RequestParam String email) {
        return accounts.byEmail(email).map(u -> new Person(u.name(), u.email()))
                .orElseThrow(() -> new MoneyRequests.NotFoundException("nobody has this email"));
    }

    /** 201: decided, COMPLETED or FAILED. 202: not decided yet; ask again with GET /api/requests/{id}. */
    @PostMapping("/transfers")
    public ResponseEntity<RequestView> transfer(@RequestAttribute(WebSecurity.USER) User user, @RequestHeader("Idempotency-Key") String key,
                                                @Valid @RequestBody TransferRequest body) {
        requireKey(key);
        String note = body.note() == null || body.note().isBlank() ? null : body.note().strip();
        return answer(user, requests.transfer(user, key, body.toEmail(), body.amount(), note));
    }

    @PostMapping("/top-ups")
    public ResponseEntity<RequestView> topUp(@RequestAttribute(WebSecurity.USER) User user, @RequestHeader("Idempotency-Key") String key,
                                             @Valid @RequestBody TopUpRequest body) {
        requireKey(key);
        return answer(user, requests.topUp(user, key, body.amount(), body.cardToken()));
    }

    @PostMapping("/withdrawals")
    public ResponseEntity<RequestView> withdraw(@RequestAttribute(WebSecurity.USER) User user, @RequestHeader("Idempotency-Key") String key,
                                                @Valid @RequestBody WithdrawalRequest body) {
        requireKey(key);
        return answer(user, requests.withdraw(user, key, body.amount()));
    }

    public record Settings(String journeyUrl) {
    }

    @GetMapping("/settings")
    public Settings settings() {
        return new Settings(journeyUrl == null || journeyUrl.isBlank() ? null : journeyUrl);
    }

    @GetMapping("/cards")
    public List<Card> cards() {
        return CARDS;
    }

    private ResponseEntity<RequestView> answer(User user, MoneyRequests.Answer answer) {
        HttpStatus status = answer.request().status() == MoneyRequest.Status.PENDING ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
        return ResponseEntity.status(status).header("Idempotent-Replayed", String.valueOf(answer.replayed()))
                .body(view(user, answer.request(), new HashMap<>()));
    }

    static void requireKey(String key) {
        if (key.isBlank() || key.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key must have 1 to 100 characters");
        }
    }

    /** transfer:<id> and withdrawal:<id> carry our request's id, top-up:<id> the payment's. */
    private Optional<MoneyRequest> requestOf(String reference) {
        int colon = reference.indexOf(':');
        if (colon < 0) {
            return Optional.empty();
        }
        UUID id;
        try {
            id = UUID.fromString(reference.substring(colon + 1));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return switch (reference.substring(0, colon)) {
            case "transfer", "withdrawal" -> store.get(id);
            case "top-up" -> store.byPayment(id);
            default -> Optional.empty();
        };
    }

    private RequestView view(User user, MoneyRequest r, Map<UUID, Person> people) {
        boolean sent = r.userId().equals(user.id());
        UUID other = sent ? r.counterpartyId() : r.userId();
        return new RequestView(r.id(), r.type().name(), sent ? "OUT" : "IN", r.status().name(), r.reason(), r.amount(), r.currency(),
                other == null ? null : people.computeIfAbsent(other, this::person), r.note(), r.createdAt(), r.updatedAt(),
                r.cardToken(), r.paymentId());
    }

    private Person person(UUID id) {
        return accounts.byId(id).map(u -> new Person(u.name(), u.email())).orElse(null);
    }
}
