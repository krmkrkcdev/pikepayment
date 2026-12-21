package io.pikepayment.wallet.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The screens are one page that picks what to show from the address. Opening /send directly, or reloading it, must
 * therefore give that page too and not a 404.
 */
@Controller
public class Screens {

    @GetMapping({"/login", "/signup", "/top-up", "/send", "/withdraw", "/requests/{id}"})
    public String page() {
        return "forward:/index.html";
    }
}
