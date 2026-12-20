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

import java.io.IOException;
import java.net.InetSocketAddress;

import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// A separate class from the other two FamilyNarrativeExtractionService*IntegrationTest classes for
// the same reason FamilyNarrativeExtractionUnreachableIntegrationTest is its own class -
// @DynamicPropertySource runs once per class, and this scenario needs its own
// ai.extraction.ollama.timeout-ms override (short, so the test doesn't take 15s+ to run) plus a
// fake server that deliberately never responds in time. Covers the fix distinguishing "the model
// took too long to respond" (HttpTimeoutException) from "is not reachable" (connection failure,
// covered by FamilyNarrativeExtractionUnreachableIntegrationTest) - callModel previously reported
// the same message for both, which pointed a patient at the wrong next step for a timeout.
@SpringBootTest
@Transactional
class FamilyNarrativeExtractionTimeoutIntegrationTest {

    private static HttpServer fakeServer;

    @DynamicPropertySource
    static void overrideBaseUrlAndTimeout(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/api/generate", exchange -> {
            // Never responds within the short timeout below - the client-side request timeout is
            // what's actually under test here, not anything server-side.
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.extraction.ollama.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
        registry.add("ai.extraction.ollama.timeout-ms", () -> "200");
    }

    @AfterAll
    static void stopFakeServer() {
        fakeServer.stop(0);
    }

    @Autowired private FamilyNarrativeExtractionService extractionService;
    @Autowired private AssessmentService assessmentService;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;

    private UUID sessionId;

    @BeforeEach
    void seedMinimalSessionAndStart() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_TIMEOUT_TEST_WF", 1);
        UUID templateId = createTemplate(templateService, workflowId, "NARRATIVE_EXTRACTION_TIMEOUT_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    @Test
    void reportsATimeoutDistinctlyFromAnUnreachableModel() {
        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).containsIgnoringCase("too long");
        assertThat(draft.degradedReason()).doesNotContainIgnoringCase("not reachable");
    }
}
