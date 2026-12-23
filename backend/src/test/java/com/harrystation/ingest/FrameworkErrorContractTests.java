package com.harrystation.ingest;

import com.harrystation.ingest.common.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FrameworkErrorContractTests {
    private MockMvc mvc;
    @BeforeEach void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new Routes())
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @Test void missingResourceStays404WithoutEchoingItsPath() throws Exception {
        mvc.perform(get("/missing")).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"))
            .andExpect(content().string(not(containsString("private-credential"))));
    }
    @Test void wrongMethodStays405AndPreservesAllow() throws Exception {
        mvc.perform(get("/json")).andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", containsString("POST")))
            .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }
    @Test void wrongContentTypeStays415() throws Exception {
        mvc.perform(post("/json").contentType(MediaType.TEXT_PLAIN).content("private-credential"))
            .andExpect(status().isUnsupportedMediaType())
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"))
            .andExpect(content().string(not(containsString("private-credential"))));
    }
    @Test void missingParameterStays400WithoutEchoingParameterName() throws Exception {
        mvc.perform(get("/parameter")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
            .andExpect(content().string(not(containsString("private-credential"))));
    }
    @Test void invalidPathTypeStays400WithoutEchoingItsValue() throws Exception {
        mvc.perform(get("/id/private-credential")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
            .andExpect(content().string(not(containsString("private-credential"))));
    }
    @Test void unexpectedFailureRemains500AndDoesNotLeakItsMessage() throws Exception {
        mvc.perform(get("/failure")).andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(content().string(not(containsString("private-credential"))));
    }
    @RestController static class Routes {
        @GetMapping("/missing") Object missing() throws Exception {
            throw new NoResourceFoundException(HttpMethod.GET, "private-credential", "/missing");
        }
        @PostMapping(value="/json", consumes="application/json") String json(@RequestBody String body) { return "OK"; }
        @GetMapping("/parameter") String parameter(@RequestParam("private-credential") String required) { return "OK"; }
        @GetMapping("/id/{id}") String id(@PathVariable long id) { return "OK"; }
        @GetMapping("/failure") Object failure() { throw new IllegalStateException("private-credential"); }
    }
}