package com.questionnaire.questionnaire_platform.web;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Covers the /transcribe endpoint's own wiring through MockMvc, against the same kind of fake
// local-model stand-in as SpeechToTextServiceIntegrationTest - that class covers the transcription
// logic itself, this one is about the controller layer on top of it (raw-bytes body, no `consumes`
// restriction, no session-existence check, 200-even-when-degraded contract).
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TranscribeIntegrationTest {

    private static HttpServer fakeServer;
    private static volatile int responseStatus;
    private static volatile String responseBody;

    @DynamicPropertySource
    static void overrideBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/inference", exchange -> {
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.transcription.whisper.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
    }

    @Autowired private MockMvc mockMvc;

    @BeforeEach
    void resetFakeResponse() {
        responseStatus = 200;
        responseBody = "{\"text\": \"My mother is alive.\"}";
    }

    @Test
    void returnsTheTranscriptForARecordedClip() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/transcribe", UUID.randomUUID())
                        .contentType(MediaType.parseMediaType("audio/webm"))
                        .content("fake audio bytes".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.degraded", is(false)))
                .andExpect(jsonPath("$.transcript", is("My mother is alive.")));
    }

    @Test
    void doesNotRequireTheSessionToExist() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/transcribe", UUID.randomUUID())
                        .contentType(MediaType.parseMediaType("audio/webm"))
                        .content("fake audio bytes".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());
    }

    @Test
    void returnsADegradedResponseWith200WhenTheLocalModelReturnsAnError() throws Exception {
        responseStatus = 500;
        responseBody = "boom";

        mockMvc.perform(post("/api/v1/assessment/{id}/transcribe", UUID.randomUUID())
                        .contentType(MediaType.parseMediaType("audio/webm"))
                        .content("fake audio bytes".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.degraded", is(true)));
    }
}
