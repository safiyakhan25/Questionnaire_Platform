package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.TranscriptionResponse;
import com.sun.net.httpserver.HttpServer;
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

// A separate class (and a much shorter timeout-ms override) from SpeechToTextServiceIntegrationTest
// so this test doesn't have to actually wait out the real 15s configured timeout - the fake server
// here sleeps past a 300ms timeout instead.
@SpringBootTest(properties = "ai.transcription.whisper.timeout-ms=300")
@Transactional
class SpeechToTextTimeoutIntegrationTest {

    private static HttpServer fakeServer;

    @DynamicPropertySource
    static void overrideBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/inference", exchange -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"text\": \"too late\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.transcription.whisper.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
    }

    @Autowired private SpeechToTextService speechToTextService;

    @Test
    void returnsADegradedResultOnATimeout() {
        TranscriptionResponse result = speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).isNotBlank();
        assertThat(result.transcript()).isEmpty();
    }
}
