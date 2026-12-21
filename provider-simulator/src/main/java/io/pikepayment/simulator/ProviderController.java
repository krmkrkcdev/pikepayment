package io.pikepayment.simulator;

import io.pikepayment.simulator.ProviderBooks.Request;
import io.pikepayment.simulator.ProviderBooks.Result;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProviderController {

    private final ProviderBooks books;
    private final Faults faults;
    private final Callbacks callbacks;
    private final SimulatorProperties properties;

    public ProviderController(ProviderBooks books, Faults faults, Callbacks callbacks, SimulatorProperties properties) {
        this.books = books;
        this.faults = faults;
        this.callbacks = callbacks;
        this.properties = properties;
    }

    @PostMapping("/v1/operations/{type}")
    public ResponseEntity<Result> operate(@PathVariable String type, @RequestBody Request request) throws InterruptedException {
        OperationType operation = OperationType.valueOf(type.toUpperCase(Locale.ROOT));
        String token = operation == OperationType.AUTHORIZE ? request.cardToken() : books.cardTokenOf(request.paymentRef());
        pause(Duration.ofMillis(faults.plan().latencyMillis()));
        return switch (faults.choose(operation, token)) {
            case NONE -> answer(books.process(operation, request, null));
            case DECLINE -> answer(books.process(operation, request, "do_not_honor"));
            case LOST_REQUEST -> noAnswer();
            case LOST_RESPONSE -> {
                books.process(operation, request, null);
                yield noAnswer();
            }
            case LATE_PROCESSING -> {
                later(() -> books.process(operation, request, null).ifPresent(callbacks::send));
                yield noAnswer();
            }
            case ERROR_BEFORE -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            case ERROR_AFTER -> {
                books.process(operation, request, null);
                yield ResponseEntity.internalServerError().build();
            }
            case DUPLICATE_RESPONSE -> {
                Optional<Result> result = books.process(operation, request, null);
                result.ifPresent(r -> later(() -> {
                    callbacks.send(r);
                    callbacks.send(r);
                }));
                yield answer(result);
            }
        };
    }

    /** The status query that resolves unknown outcomes. 404 means "not in my books", not "will never be". */
    @GetMapping("/v1/operations/{operationRef}")
    public ResponseEntity<Result> status(@PathVariable UUID operationRef) {
        return ResponseEntity.of(books.find(operationRef));
    }

    @PostMapping("/admin/faults")
    public Faults.Plan useFaults(@RequestBody Faults.Plan plan) {
        faults.use(plan);
        return plan;
    }

    @GetMapping("/admin/audit")
    public ProviderBooks.Audit audit() {
        return books.audit();
    }

    @GetMapping("/admin/transactions")
    public List<ProviderBooks.Movement> transactions(@RequestParam UUID payment) {
        return books.movementsOf(payment);
    }

    @GetMapping(path = "/admin/settlements/{day}", produces = "text/csv")
    public void settlement(@PathVariable LocalDate day, HttpServletResponse response) throws IOException {
        response.setContentType("text/csv");
        books.writeSettlement(day, response.getWriter());
    }

    private static ResponseEntity<Result> answer(Optional<Result> result) {
        return result.map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.status(HttpStatus.GONE).build());
    }

    private ResponseEntity<Result> noAnswer() throws InterruptedException {
        pause(properties.hang());
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
    }

    private void later(Runnable work) {
        Thread.startVirtualThread(() -> {
            try {
                pause(properties.lateDelay());
                work.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static void pause(Duration duration) throws InterruptedException {
        if (duration.isPositive()) {
            Thread.sleep(duration);
        }
    }
}
