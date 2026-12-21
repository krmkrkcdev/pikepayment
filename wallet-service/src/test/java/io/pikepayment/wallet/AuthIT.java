package io.pikepayment.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthIT extends WalletTest {

    private MockHttpServletResponse logIn(String email, String password) throws Exception {
        return send(null, null, Map.of("email", email, "password", password), "/api/auth/login");
    }

    @Test
    void aNewUserIsLoggedInAndTheSessionEndsWithLogout() throws Exception {
        Person ayse = signUp("Ayse");
        assertThat(ayse.session().isHttpOnly()).isTrue();
        assertThat(ayse.session().getAttribute("SameSite")).isEqualTo("Strict");
        assertThat(read(fetch(ayse, "/api/me")).get("email").asString()).isEqualTo(ayse.email());

        assertThat(send(ayse, null, Map.of(), "/api/auth/logout").getStatus()).isEqualTo(204);
        assertThat(fetch(ayse, "/api/me").getStatus()).isEqualTo(401);
    }

    @Test
    void anEmailBelongsToOneUserWhateverItsCase() throws Exception {
        Person ayse = signUp("Ayse");
        var again = send(null, null, Map.of("email", ayse.email().toUpperCase(), "name", "Other", "password", "another long password"),
                "/api/auth/signup");
        assertThat(again.getStatus()).isEqualTo(409);
        assertThat(read(again).get("code").asString()).isEqualTo("email_taken");
        assertThat(logIn(" " + ayse.email().toUpperCase() + " ", "correct horse battery").getStatus()).isEqualTo(200);
    }

    @Test
    void aWrongPasswordAndAnUnknownEmailGetTheSameAnswer() throws Exception {
        Person ayse = signUp("Ayse");
        var wrong = logIn(ayse.email(), "not the password");
        var unknown = logIn("nobody-" + ayse.email(), "not the password");
        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(wrong.getContentAsString()).isEqualTo(unknown.getContentAsString());
        assertThat(wrong.getCookie("pp_session")).isNull();
    }

    @Test
    void afterFiveFailuresEvenTheRightPasswordWaits() throws Exception {
        Person ayse = signUp("Ayse");
        for (int i = 0; i < 5; i++) {
            assertThat(logIn(ayse.email(), "guess number " + i).getStatus()).isEqualTo(401);
        }
        var blocked = logIn(ayse.email(), "correct horse battery");
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader("Retry-After")).isNotNull();
        // Another user is not affected.
        Person mehmet = signUp("Mehmet");
        assertThat(logIn(mehmet.email(), "correct horse battery").getStatus()).isEqualTo(200);

        clock.advance(Duration.ofMinutes(16));
        assertThat(logIn(ayse.email(), "correct horse battery").getStatus()).isEqualTo(200);
    }

    @Test
    void aSessionExpires() throws Exception {
        Person ayse = signUp("Ayse");
        assertThat(fetch(ayse, "/api/wallet").getStatus()).isEqualTo(200);
        clock.advance(Duration.ofHours(13));
        assertThat(fetch(ayse, "/api/wallet").getStatus()).isEqualTo(401);
        assertThat(fetch(null, "/api/wallet").getStatus()).isEqualTo(401);
    }

    @Test
    void aRequestFromAnotherSiteIsRefused() throws Exception {
        Person ayse = signUp("Ayse");
        var evil = mockMvc.perform(post("/api/auth/logout").cookie(ayse.session()).header("Origin", "https://evil.example"))
                .andReturn().getResponse();
        assertThat(evil.getStatus()).isEqualTo(403);
        assertThat(read(evil).get("code").asString()).isEqualTo("forbidden_origin");
        var crossSite = mockMvc.perform(post("/api/auth/logout").cookie(ayse.session()).header("Sec-Fetch-Site", "cross-site"))
                .andReturn().getResponse();
        assertThat(crossSite.getStatus()).isEqualTo(403);
        // Reading is allowed: it changes nothing, and the browser does not show another site the answer.
        assertThat(mockMvc.perform(get("/api/me").cookie(ayse.session()).header("Origin", "https://evil.example")).andReturn()
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(post("/api/auth/logout").cookie(ayse.session()).header("Origin", "http://localhost:18084")
                .contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse().getStatus()).isEqualTo(204);
    }

    @Test
    void everyAddressOfTheScreensOpensTheScreens() throws Exception {
        for (String path : new String[] {"/send", "/top-up", "/requests/" + java.util.UUID.randomUUID()}) {
            assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getForwardedUrl()).isEqualTo("/index.html");
        }
        assertThat(fetch(null, "/api/settings").getStatus()).isEqualTo(401);
    }

    @Test
    void aShortPasswordIsRefusedWithTheFieldThatIsWrong() throws Exception {
        var response = send(null, null, Map.of("email", "short@example.com", "name", "Short", "password", "123"), "/api/auth/signup");
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(read(response).get("code").asString()).isEqualTo("invalid");
        assertThat(read(response).get("fields").toString()).contains("password");
    }

    @Test
    void onlyAHashOfTheSessionAndOfThePasswordIsStored() throws Exception {
        Person ayse = signUp("Ayse");
        String hash = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id = ?", String.class, ayse.id());
        assertThat(hash).startsWith("$2a$").doesNotContain("correct horse battery");
        // What is stored is the SHA-256 of the token, so the table alone does not let anybody in.
        Integer hashed = jdbc.queryForObject("SELECT count(*) FROM user_session WHERE user_id = ? AND token_hash = sha256(convert_to(?, 'UTF8'))",
                Integer.class, ayse.id(), ayse.session().getValue());
        assertThat(hashed).isEqualTo(1);
    }
}
