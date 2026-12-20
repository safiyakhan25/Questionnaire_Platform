package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.TranscriptionResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

// Covers SpeechToTextService against a fake local whisper.cpp stand-in - the real whisper.cpp
// server isn't installed in this environment by default, so this exercises the multipart-request-
// building and response-parsing logic the same way FamilyNarrativeExtractionServiceIntegrationTest
// covers the other local-HTTP-service integration (Ollama): a fake com.sun.net.httpserver.HttpServer
// plus @DynamicPropertySource overriding the base-url.
@SpringBootTest
@Transactional
class SpeechToTextServiceIntegrationTest {

    private static HttpServer fakeServer;
    private static volatile int responseStatus;
    private static volatile String responseBody;
    private static volatile String lastRequestContentType;
    private static volatile byte[] lastRequestBody;

    @DynamicPropertySource
    static void overrideBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/inference", exchange -> {
            lastRequestContentType = exchange.getRequestHeaders().getFirst("Content-Type");
            lastRequestBody = exchange.getRequestBody().readAllBytes();
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.transcription.whisper.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
    }

    @BeforeEach
    void resetFakeResponse() {
        responseStatus = 200;
        responseBody = "{\"text\": \"My mother is alive.\"}";
    }

    @Autowired private SpeechToTextService speechToTextService;

    @Test
    void returnsTheTranscriptFromAWellFormedWhisperResponse() {
        TranscriptionResponse result = speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(result.degraded()).isFalse();
        assertThat(result.degradedReason()).isNull();
        assertThat(result.transcript()).isEqualTo("My mother is alive.");
    }

    @Test
    void sendsTheAudioAsAMultipartFilePartNamedFile() {
        speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(lastRequestContentType).startsWith("multipart/form-data; boundary=");
        String sentBody = new String(lastRequestBody, StandardCharsets.UTF_8);
        assertThat(sentBody).contains("name=\"file\"");
        assertThat(sentBody).contains("filename=\"audio.webm\"");
        assertThat(sentBody).contains("Content-Type: audio/webm");
        assertThat(sentBody).contains("hello");
    }

    @Test
    void returnsADegradedResultWhenWhisperReturnsANonTwoHundredStatus() {
        responseStatus = 500;
        responseBody = "boom";

        TranscriptionResponse result = speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).isNotBlank();
        assertThat(result.transcript()).isEmpty();
    }

    @Test
    void returnsADegradedResultWhenWhisperOutputIsNotValidJson() {
        responseBody = "not json";

        TranscriptionResponse result = speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).isNotBlank();
    }
}
