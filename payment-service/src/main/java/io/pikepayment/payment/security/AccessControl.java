package io.pikepayment.payment.security;

import io.pikepayment.payment.PaymentProperties;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.PaymentStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * {@code /v1} needs a merchant's API key, {@code /admin} the operator's token.
 *
 * <p>Interceptors and not a servlet filter: their patterns are matched against the same parsed path that selects the
 * controller, so there is no spelling of a URL that reaches a controller but slips past the check.
 */
@Configuration
public class AccessControl implements WebMvcConfigurer {

    public static final String MERCHANT = "merchant";
    private static final String BEARER = "Bearer ";

    private final PaymentStore store;
    private final String adminToken;

    public AccessControl(PaymentStore store, PaymentProperties properties) {
        this.store = store;
        this.adminToken = properties.adminToken();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
                return Hashes.equal(adminToken, request.getHeader("X-Admin-Token")) || reject(response);
            }
        }).addPathPatterns("/admin/**");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
                Optional<Merchant> merchant = authenticate(request.getHeader("Authorization"));
                merchant.ifPresent(m -> request.setAttribute(MERCHANT, m));
                return merchant.isPresent() || reject(response);
            }
        }).addPathPatterns("/v1/**");
    }

    /** A plain SHA-256 is enough here: the key has 256 random bits, so there is nothing to guess. */
    private Optional<Merchant> authenticate(String header) {
        return header == null || !header.startsWith(BEARER) ? Optional.empty()
                : store.merchantByKeyHash(Hashes.sha256(header.substring(BEARER.length())));
    }

    private static boolean reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"title\":\"Unauthorized\",\"status\":401}");
        return false;
    }
}
