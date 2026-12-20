package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.TranscriptionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

// Phase 2 Ticket 5: forwards a patient's recorded audio to a locally-hosted whisper.cpp server
// instance (its bundled examples/server, /inference route) and returns the transcript - never
// writes the audio to disk itself, so there is nothing of the patient's voice left to clean up once
// this method returns (see docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md §7.1).
// Same degrade-not-throw discipline as FamilyNarrativeExtractionService: an unreachable/misbehaving
// local model must let the patient fall back to typed input, never an error page.
@Service
public class SpeechToTextService {

    private static final Logger log = LoggerFactory.getLogger(SpeechToTextService.class);

    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient httpClient;

    public SpeechToTextService(
            ObjectMapper objectMapper,
            @Value("${ai.transcription.whisper.base-url}") String baseUrl,
            @Value("${ai.transcription.whisper.timeout-ms}") long timeoutMs) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
    }

    public TranscriptionResponse transcribe(byte[] audio, String contentType) {
        String boundary = "----QPBoundary" + UUID.randomUUID();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/inference"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofByteArray(buildMultipartBody(audio, contentType, boundary)))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Local transcription model call failed", e);
            return degraded("The local transcription model is not reachable.");
        }

        if (response.statusCode() != 200) {
            log.warn("Local transcription model returned HTTP {}", response.statusCode());
            return degraded("The local transcription model returned an unexpected response.");
        }

        try {
            JsonNode body = objectMapper.readTree(response.body());
            String transcript = body.path("text").asString().strip();
            return new TranscriptionResponse(transcript, false, null);
        } catch (RuntimeException e) {
            // Deliberately broad: a malformed/unexpected response body degrades the result, it
            // never propagates as a 500 - same discipline as FamilyNarrativeExtractionService.
            log.warn("Could not parse the local transcription model's output", e);
            return degraded("The local transcription model's output could not be understood.");
        }
    }

    private TranscriptionResponse degraded(String reason) {
        return new TranscriptionResponse("", true, reason);
    }

    // whisper.cpp's bundled server (examples/server) expects multipart/form-data with the audio in
    // a "file" part - not a raw-bytes body - and returns {"text": "..."} for response_format=json
    // (confirmed against examples/server/{README.md,server.cpp} in the ggml-org/whisper.cpp repo).
    private byte[] buildMultipartBody(byte[] audio, String contentType, String boundary) {
        String effectiveContentType = contentType != null && !contentType.isBlank()
                ? contentType
                : "application/octet-stream";
        String filename = "audio." + inferExtension(effectiveContentType);

        String filePartHeader = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + effectiveContentType + "\r\n\r\n";
        String responseFormatPart = "\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"response_format\"\r\n\r\n"
                + "json\r\n"
                + "--" + boundary + "--\r\n";

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(filePartHeader.getBytes(StandardCharsets.UTF_8));
            out.write(audio);
            out.write(responseFormatPart.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // ByteArrayOutputStream never actually throws IOException on write().
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static String inferExtension(String contentType) {
        int slash = contentType.indexOf('/');
        if (slash < 0) {
            return "webm";
        }
        String subtype = contentType.substring(slash + 1);
        int semicolon = subtype.indexOf(';');
        if (semicolon >= 0) {
            subtype = subtype.substring(0, semicolon);
        }
        subtype = subtype.strip();
        return subtype.isEmpty() ? "webm" : subtype;
    }
}
