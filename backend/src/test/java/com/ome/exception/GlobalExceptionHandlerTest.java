package com.ome.exception;

import com.ome.sequencer.SequencerRejectedException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void validationRejectionIs400WithAllErrors() throws Exception {
        mvc.perform(get("/throw/validation"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Order rejected"))
                .andExpect(jsonPath("$.stage").value("VALIDATION"))
                .andExpect(jsonPath("$.errors.length()").value(2))
                .andExpect(jsonPath("$.errors[0].field").value("price"))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_TICK_SIZE"))
                .andExpect(jsonPath("$.errors[1].code").value("INVALID_LOT_SIZE"));
    }

    @Test
    void riskRejectionIs422() throws Exception {
        mvc.perform(get("/throw/risk"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.stage").value("RISK"))
                .andExpect(jsonPath("$.errors[0].code").value("PRICE_OUTSIDE_BAND"));
    }

    @Test
    void unknownInstrumentIs404() throws Exception {
        mvc.perform(get("/throw/instrument"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Unknown instrument: DOGE-USD"));
    }

    @Test
    void queueFullIs503WithRetryAfter() throws Exception {
        mvc.perform(get("/throw/sequencer/QUEUE_FULL"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.title").value("Engine busy"));
    }

    @Test
    void shutDownIs503AndUnknownSymbolIs404() throws Exception {
        mvc.perform(get("/throw/sequencer/SHUT_DOWN")).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/throw/sequencer/UNKNOWN_SYMBOL")).andExpect(status().isNotFound());
    }

    @Test
    void exceptionsWrappedByFuturesAreUnwrapped() throws Exception {
        mvc.perform(get("/throw/wrapped"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.stage").value("RISK"));
    }

    @Test
    void beanValidationFailureIs400() throws Exception {
        mvc.perform(post("/throw/body").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_FORMAT"));
    }

    @Test
    void malformedJsonIs400() throws Exception {
        mvc.perform(post("/throw/body").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_FORMAT"));
    }

    @Test
    void wrongParameterTypeIs400() throws Exception {
        mvc.perform(get("/throw/param").param("depth", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("depth"));
    }

    @Test
    void databaseOutageIs503WithRetryAfter() throws Exception {
        mvc.perform(get("/throw/database"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.title").value("Storage unavailable"));
    }

    @Test
    void unexpectedErrorIs500WithoutLeakingDetails() throws Exception {
        mvc.perform(get("/throw/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"));
    }

    // ---------------------------------------------------------------- test controller

    record Body(@NotBlank String name) {
    }

    @RestController
    static class ThrowingController {

        @GetMapping("/throw/validation")
        void validation() {
            throw new OrderRejectedException(OrderRejectedException.Stage.VALIDATION, List.of(
                    new ValidationError("price", ErrorCode.INVALID_TICK_SIZE, "bad tick"),
                    new ValidationError("quantity", ErrorCode.INVALID_LOT_SIZE, "bad lot")));
        }

        @GetMapping("/throw/risk")
        void risk() {
            throw riskException();
        }

        @GetMapping("/throw/instrument")
        void instrument() {
            throw new InstrumentNotFoundException("DOGE-USD");
        }

        @GetMapping("/throw/sequencer/{reason}")
        void sequencer(@PathVariable SequencerRejectedException.Reason reason) {
            throw new SequencerRejectedException(reason, "BTC-USD");
        }

        @GetMapping("/throw/wrapped")
        Object wrapped() {
            return CompletableFuture.failedFuture(riskException()).join();
        }

        @PostMapping("/throw/body")
        void body(@Valid @RequestBody Body body) {
        }

        @GetMapping("/throw/param")
        void param(@RequestParam int depth) {
        }

        @GetMapping("/throw/database")
        void database() {
            throw new org.springframework.dao.DataAccessResourceFailureException("connection refused");
        }

        @GetMapping("/throw/unexpected")
        void unexpected() {
            throw new IllegalStateException("secret internal detail");
        }

        private static OrderRejectedException riskException() {
            return new OrderRejectedException(OrderRejectedException.Stage.RISK, List.of(
                    new ValidationError("price", ErrorCode.PRICE_OUTSIDE_BAND, "too far")));
        }
    }
}
