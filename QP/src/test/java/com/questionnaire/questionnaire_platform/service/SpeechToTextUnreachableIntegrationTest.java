package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.TranscriptionResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

// A separate class from SpeechToTextServiceIntegrationTest because the "unreachable" scenario needs
// a base-url that nothing is actually listening on - @DynamicPropertySource only runs once per
// class, so it can't share a class with tests against a running fake server.
@SpringBootTest
@Transactional
class SpeechToTextUnreachableIntegrationTest {

    @DynamicPropertySource
    static void pointAtAnUnboundPort(DynamicPropertyRegistry registry) throws IOException {
        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        // Closed immediately above - guarantees a connection-refused, not a hang, when the service
        // tries to reach it.
        registry.add("ai.transcription.whisper.base-url", () -> "http://localhost:" + freePort);
    }

    @Autowired private SpeechToTextService speechToTextService;

    @Test
    void returnsADegradedResultWhenTheLocalModelServiceIsUnreachable() {
        TranscriptionResponse result = speechToTextService.transcribe("hello".getBytes(StandardCharsets.UTF_8), "audio/webm");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).isNotBlank();
        assertThat(result.transcript()).isEmpty();
    }
}
