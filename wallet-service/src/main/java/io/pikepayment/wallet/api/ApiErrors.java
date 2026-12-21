package io.pikepayment.wallet.api;

import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.LoginThrottle;
import io.pikepayment.wallet.money.MoneyRequests;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Every error carries a code that the screens translate; the detail is for developers. */
@RestControllerAdvice
public class ApiErrors extends ResponseEntityExceptionHandler {

    public static class LedgerUnavailableException extends RuntimeException {
    }

    @ExceptionHandler(Accounts.EmailTakenException.class)
    ProblemDetail emailTaken() {
        return problem(HttpStatus.CONFLICT, "email_taken", "an account with this email exists");
    }

    @ExceptionHandler(Accounts.BadCredentialsException.class)
    ProblemDetail badCredentials() {
        return problem(HttpStatus.UNAUTHORIZED, "bad_credentials", "the email or the password is wrong");
    }

    @ExceptionHandler(LoginThrottle.TooManyAttemptsException.class)
    ResponseEntity<ProblemDetail> tooMany(LoginThrottle.TooManyAttemptsException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, e.retryAfter().toSeconds())))
                .body(problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts", "too many failed logins, wait a little"));
    }

    @ExceptionHandler(MoneyRequests.KeyReusedException.class)
    ProblemDetail keyReused() {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "key_reused", "this Idempotency-Key was used with a different request");
    }

    @ExceptionHandler(MoneyRequests.NotFoundException.class)
    ProblemDetail notFound(MoneyRequests.NotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "not_found", e.getMessage());
    }

    @ExceptionHandler(LedgerUnavailableException.class)
    ProblemDetail ledgerUnavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "ledger_unavailable", "the ledger did not answer, try again");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, "bad_request", e.getMessage());
    }

    /** Spring's own answers, for example to a missing header or a field that breaks a rule, get a code too. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers, HttpStatusCode status,
                                                             WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, status, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem
                && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
            problem.setProperty("code", "invalid");
            if (ex instanceof MethodArgumentNotValidException invalid) {
                problem.setProperty("fields", invalid.getFieldErrors().stream().map(FieldError::getField).distinct().toList());
            }
        }
        return response;
    }

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
