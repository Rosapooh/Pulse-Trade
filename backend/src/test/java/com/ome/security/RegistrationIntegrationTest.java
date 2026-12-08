package com.ome.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Anyone with the link can get an account: sign-up and one-click guests, through the real API.
 * Each test uses its own client address (X-Forwarded-For), so the per-client limits don't mix.
 */
@SpringBootTest(properties = {
        "ome.security.registration.per-client-per-hour=3",
        "ome.security.failed-logins-per-10-minutes=3"
})
@AutoConfigureMockMvc
class RegistrationIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    @Test
    void signUpCreatesAnAccountThatIsSignedInAtOnceAndCanSignInAgain() throws Exception {
        JsonNode token = body(register("10.0.0.1", "Carol_1", "correct horse").andExpect(status().isCreated()));

        mvc.perform(get("/api/account").header("Authorization", "Bearer " + token.get("accessToken").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account").value("carol_1"));        // usernames are lowercase
        login("10.0.0.1", "CAROL_1", "correct horse").andExpect(status().isOk()); // any case signs in
        login("10.0.0.1", "carol_1", "wrong password").andExpect(status().isUnauthorized());
    }

    @Test
    void takenReservedAndInvalidNamesAndWeakPasswordsAreRefused() throws Exception {
        register("10.0.0.2", "dave", "password1").andExpect(status().isCreated());

        register("10.0.0.2", "DAVE", "password1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Sign-up rejected"))
                .andExpect(jsonPath("$.errors[0].code").value("USERNAME_TAKEN"));
        // the market maker trades without balance checks: its name must never be claimable
        for (String reserved : new String[]{"market-maker", "alice", "admin", "guest-abc123"}) {
            register("10.0.0.2", reserved, "password1").andExpect(status().isConflict());
        }
        register("10.0.0.2", "ab", "password1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_USERNAME"));
        register("10.0.0.2", "has space", "password1").andExpect(status().isBadRequest());
        register("10.0.0.2", "erin", "short").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("WEAK_PASSWORD"));
    }

    @Test
    void guestsGetARandomAccountTheBrowserCanSignInAgain() throws Exception {
        JsonNode guest = body(mvc.perform(post("/api/auth/guest").header("X-Forwarded-For", "10.0.0.3"))
                .andExpect(status().isCreated()));
        String username = guest.get("username").asText();

        assertThat(username).matches("guest-[a-z2-9]{6}");
        assertThat(guest.get("password").asText()).hasSizeGreaterThanOrEqualTo(20);
        mvc.perform(get("/api/account").header("Authorization", "Bearer " + guest.get("accessToken").asText()))
                .andExpect(jsonPath("$.account").value(username));
        login("10.0.0.3", username, guest.get("password").asText()).andExpect(status().isOk());

        JsonNode second = body(mvc.perform(post("/api/auth/guest").header("X-Forwarded-For", "10.0.0.3")));
        assertThat(second.get("username").asText()).isNotEqualTo(username);
    }

    @Test
    void signUpsArePerClientLimited() throws Exception {
        for (int i = 0; i < 3; i++) {
            register("10.0.0.4", "frank" + i, "password1").andExpect(status().isCreated());
        }
        register("10.0.0.4", "frank3", "password1").andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "300"));
        mvc.perform(post("/api/auth/guest").header("X-Forwarded-For", "10.0.0.4")).andExpect(status().isTooManyRequests());
        // a spoofed first hop doesn't help: the last entry is the address our proxy saw
        register("1.2.3.4, 10.0.0.4", "frank4", "password1").andExpect(status().isTooManyRequests());
        register("10.0.0.5", "frank5", "password1").andExpect(status().isCreated());   // other visitors are fine
    }

    @Test
    void repeatedFailedSignInsAreThrottled() throws Exception {
        for (int i = 0; i < 3; i++) {
            login("10.0.0.6", "alice", "nope").andExpect(status().isUnauthorized());
        }
        login("10.0.0.6", "alice", "alice123").andExpect(status().isTooManyRequests());
        login("10.0.0.7", "alice", "alice123").andExpect(status().isOk());
    }

    private ResultActions register(String client, String username, String password) throws Exception {
        return mvc.perform(post("/api/auth/register").header("X-Forwarded-For", client).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("username", username, "password", password))));
    }

    private ResultActions login(String client, String username, String password) throws Exception {
        return mvc.perform(post("/api/auth/token").header("X-Forwarded-For", client).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("username", username, "password", password))));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
