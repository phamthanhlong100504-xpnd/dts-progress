package com.dts.progress.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    @RestController
    static class TestController {
        @GetMapping("/boom")
        String boom() {
            throw new IllegalStateException("SELECT * FROM secret_table failed");
        }

        @GetMapping("/bad-arg")
        String badArg() {
            throw new IllegalArgumentException("Invalid reporting interval");
        }

        @GetMapping("/conflict")
        String conflict() {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Projection not ready");
        }

        @GetMapping("/need-param")
        String needParam(@RequestParam String licenseClass) {
            return licenseClass;
        }
    }

    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void unexpectedErrorDoesNotLeakExceptionDetails() throws Exception {
        mockMvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("SYS-500"))
                .andExpect(jsonPath("$.message").value("Internal server error"));
    }

    @Test
    void illegalArgumentReturnsBadRequest() throws Exception {
        mockMvc.perform(get("/bad-arg"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"))
                .andExpect(jsonPath("$.message").value("Invalid reporting interval"));
    }

    @Test
    void responseStatusExceptionPreservesStatus() throws Exception {
        mockMvc.perform(get("/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("HTTP-409"))
                .andExpect(jsonPath("$.message").value("Projection not ready"));
    }

    @Test
    void missingRequestParamReturnsBadRequest() throws Exception {
        mockMvc.perform(get("/need-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"));
    }
}
