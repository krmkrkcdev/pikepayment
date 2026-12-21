package io.pikepayment.wallet.api;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class AuthController {

    /** BCrypt reads at most 72 bytes; a longer password would only look stronger than it is. */
    public record SignUp(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 60) String name,
                         @NotBlank @Size(min = 10, max = 64) String password) {
    }

    public record LogIn(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 64) String password) {
    }

    private final Accounts accounts;
    private final boolean secureCookie;

    public AuthController(Accounts accounts, WalletProperties properties) {
        this.accounts = accounts;
        this.secureCookie = properties.session().secureCookie();
    }

    @PostMapping("/auth/signup")
    public ResponseEntity<User> signUp(@Valid @RequestBody SignUp request) {
        return withSession(HttpStatus.CREATED, accounts.signUp(request.email(), request.name(), request.password()));
    }

    @PostMapping("/auth/login")
    public ResponseEntity<User> logIn(@Valid @RequestBody LogIn request) {
        return withSession(HttpStatus.OK, accounts.logIn(request.email(), request.password()));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logOut(HttpServletRequest request) {
        WebSecurity.token(request).ifPresent(accounts::logOut);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    @GetMapping("/me")
    public User me(@RequestAttribute(WebSecurity.USER) User user) {
        return user;
    }

    private ResponseEntity<User> withSession(HttpStatus status, Accounts.Session session) {
        return ResponseEntity.status(status).header(HttpHeaders.SET_COOKIE, cookie(session.token(), session.ttl())).body(session.user());
    }

    /** HttpOnly: page scripts cannot read it, so an injected script cannot steal the session. */
    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(WebSecurity.COOKIE, value).httpOnly(true).secure(secureCookie).sameSite("Strict").path("/")
                .maxAge(maxAge).build().toString();
    }
}
