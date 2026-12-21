package io.pikepayment.wallet.api;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.User;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Two checks before a controller runs.
 *
 * <p>Origin: the session cookie is SameSite=Strict, so browsers do not send it with requests that other sites start.
 * In addition, a request that changes something and comes from another origin is refused outright. Together they
 * stop cross-site request forgery without a CSRF token.
 *
 * <p>Session: every /api call except sign-up and login needs a valid session cookie.
 */
@Configuration
public class WebSecurity implements WebMvcConfigurer {

    public static final String COOKIE = "pp_session";
    public static final String USER = "wallet.user";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final Accounts accounts;
    private final Set<String> allowedOrigins;

    public WebSecurity(Accounts accounts, WalletProperties properties) {
        this.accounts = accounts;
        this.allowedOrigins = Set.copyOf(properties.allowedOrigins());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                if (SAFE_METHODS.contains(request.getMethod())) {
                    return true;
                }
                String origin = request.getHeader("Origin");
                boolean crossSite = "cross-site".equals(request.getHeader("Sec-Fetch-Site"));
                if (crossSite || origin != null && !allowedOrigins.contains(origin)) {
                    return refuse(response, HttpStatus.FORBIDDEN, "forbidden_origin", "requests from other sites are not accepted");
                }
                return true;
            }
        }).addPathPatterns("/api/**");

        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                Optional<User> user = token(request).flatMap(accounts::userOf);
                if (user.isEmpty()) {
                    return refuse(response, HttpStatus.UNAUTHORIZED, "unauthenticated", "log in first");
                }
                request.setAttribute(USER, user.get());
                return true;
            }
        }).addPathPatterns("/api/**").excludePathPatterns("/api/auth/signup", "/api/auth/login");
    }

    static Optional<String> token(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        return cookies == null ? Optional.empty()
                : Arrays.stream(cookies).filter(c -> COOKIE.equals(c.getName())).map(Cookie::getValue).findFirst();
    }

    private static boolean refuse(HttpServletResponse response, HttpStatus status, String code, String detail) throws Exception {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"status\":" + status.value() + ",\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"}");
        return false;
    }
}
