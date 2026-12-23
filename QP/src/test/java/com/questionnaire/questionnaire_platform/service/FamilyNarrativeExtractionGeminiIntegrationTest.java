package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// Covers the Gemini provider path (ai.extraction.provider=gemini) added alongside the existing
// local-Ollama and Bedrock ones - a fake HTTP server stands in for Google's Generative Language API
// the same way FamilyNarrativeExtractionServiceIntegrationTest's fake server stands in for Ollama,
// so this never calls real Google infrastructure or spends real quota. Exercises callGemini's own
// request/response wiring (API key header, model-name-in-path, the candidates[0].content.parts[0]
// .text envelope unwrap) and toGeminiSchema (the lowercase-to-uppercase "type" conversion) - never
// the real Gemini API's actual schema validation, which only a real call against a real key proves.
@SpringBootTest
@Transactional
class FamilyNarrativeExtractionGeminiIntegrationTest {

    private static HttpServer fakeServer;
    private static volatile int responseStatus;
    private static volatile String responseBody;
    private static volatile String lastRequestBody;
    private static volatile String lastApiKeyHeader;
    private static final AtomicInteger requestCount = new AtomicInteger(0);
    // Number of leading requests the fake server answers with a 503 "overloaded" response before
    // falling back to responseStatus/responseBody - lets a test simulate the real API's own
    // observed "overloaded, then recovers" and "still overloaded" behavior.
    private static volatile int failFirstNAttemptsWith503;

    @DynamicPropertySource
    static void overrideGeminiProvider(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/v1beta/models/test-gemini-model:generateContent", exchange -> {
            lastRequestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastApiKeyHeader = exchange.getRequestHeaders().getFirst("x-goog-api-key");
            int attempt = requestCount.incrementAndGet();
            int status = attempt <= failFirstNAttemptsWith503 ? 503 : responseStatus;
            String bodyText = attempt <= failFirstNAttemptsWith503
                    ? "{\"error\":{\"code\":503,\"message\":\"high demand\",\"status\":\"UNAVAILABLE\"}}"
                    : responseBody;
            byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.extraction.provider", () -> "gemini");
        registry.add("ai.extraction.gemini.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
        registry.add("ai.extraction.gemini.model", () -> "test-gemini-model");
        registry.add("ai.extraction.gemini.api-key", () -> "test-api-key");
    }

    @AfterAll
    static void stopFakeServer() {
        fakeServer.stop(0);
    }

    @BeforeEach
    void resetFakeResponse() {
        responseStatus = 200;
        responseBody = "{}";
        requestCount.set(0);
        failFirstNAttemptsWith503 = 0;
    }

    @Autowired private FamilyNarrativeExtractionService extractionService;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;
    @Autowired private ObjectMapper objectMapper;

    private UUID sessionId;

    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_GEMINI_TEST_WF", 1);
        UUID templateId = createTemplate(
                templateService, workflowId, "NARRATIVE_EXTRACTION_GEMINI_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    // Builds a real Gemini-shaped candidates response around the given inner draft JSON, exactly
    // the way the real API nests generated text under candidates[0].content.parts[0].text.
    private void fakeGeminiResponse(String innerJson) {
        Map<String, Object> part = Map.of("text", innerJson);
        Map<String, Object> content = Map.of("parts", java.util.List.of(part));
        Map<String, Object> candidate = Map.of("content", content, "finishReason", "STOP");
        responseBody = objectMapper.writeValueAsString(Map.of("candidates", java.util.List.of(candidate)));
    }

    @Test
    void returnsAValidatedNonDegradedDraftWhenGeminiRespondsWithWellFormedOutput() {
        fakeGeminiResponse("{\"probandAnswers\":[{\"answerKey\":\"first_name\",\"value\":\"Jane\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My name is Jane.");

        assertThat(draft.degraded()).isFalse();
        assertThat(draft.probandAnswers()).hasSize(1);
        assertThat(draft.probandAnswers().get(0).value().asString()).isEqualTo("Jane");
    }

    @Test
    void sendsTheApiKeyAsAHeaderAndTheSchemaWithUppercaseTypes() {
        fakeGeminiResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        assertThat(lastApiKeyHeader).isEqualTo("test-api-key");
        assertThat(lastRequestBody).contains("\"responseMimeType\":\"application/json\"");
        assertThat(lastRequestBody).contains("\"type\":\"OBJECT\"");
        assertThat(lastRequestBody).doesNotContain("\"type\":\"object\"");
    }

    @Test
    void returnsADegradedDraftWhenGeminiReturnsNoCandidates() {
        responseBody = "{\"candidates\":[]}";

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).containsIgnoringCase("no usable output");
    }

    @Test
    void returnsADegradedDraftWhenGeminiRateLimits() {
        responseStatus = 429;
        responseBody = "{\"error\":{\"code\":429,\"message\":\"Resource exhausted\",\"status\":\"RESOURCE_EXHAUSTED\"}}";

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).containsIgnoringCase("rate-limited");
    }

    @Test
    void returnsADegradedDraftWhenGeminiReturnsANonTwoHundredStatus() {
        responseStatus = 403;
        responseBody = "{\"error\":{\"code\":403,\"message\":\"API key not valid\",\"status\":\"PERMISSION_DENIED\"}}";

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).containsIgnoringCase("unexpected response");
    }

    // Confirmed directly against the real API: Google's free-tier models return this transiently
    // under real demand spikes, recovering within a couple of seconds - this reproduces exactly
    // that "overloaded once, then fine" shape against the fake server.
    @Test
    void retriesOnceOnOverloadAndSucceedsOnceTheModelRecovers() {
        failFirstNAttemptsWith503 = 1;
        fakeGeminiResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isFalse();
        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void returnsADegradedDraftWithAClearMessageWhenGeminiStaysOverloadedAfterRetrying() {
        failFirstNAttemptsWith503 = Integer.MAX_VALUE;

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).containsIgnoringCase("temporarily overloaded");
        assertThat(requestCount.get()).isEqualTo(3);
    }
}
