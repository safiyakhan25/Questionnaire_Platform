package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.dto.TemplateNarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// A separate class from FamilyNarrativeExtractionServiceIntegrationTest because the "unreachable"
// scenario needs a base-url that nothing is actually listening on - @DynamicPropertySource only
// runs once per class, so it can't share a class with tests against a running fake server.
@SpringBootTest
@Transactional
class FamilyNarrativeExtractionUnreachableIntegrationTest {

    @DynamicPropertySource
    static void pointAtAnUnboundPort(DynamicPropertyRegistry registry) throws IOException {
        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        // Closed immediately above - guarantees a connection-refused, not a hang, when the
        // service tries to reach it.
        registry.add("ai.extraction.ollama.base-url", () -> "http://localhost:" + freePort);
    }

    @Autowired private FamilyNarrativeExtractionService extractionService;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;

    private UUID sessionId;
    private UUID templateId;

    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_UNREACHABLE_TEST_WF", 1);
        templateId = createTemplate(templateService, workflowId, "NARRATIVE_EXTRACTION_UNREACHABLE_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    @Test
    void returnsADegradedDraftWhenTheLocalModelServiceIsUnreachable() {
        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
        assertThat(draft.probandAnswers()).isEmpty();
        assertThat(draft.familyMembers()).isEmpty();
        assertThat(draft.unmatchedFragments()).isEmpty();
    }

    // Phase 2 Ticket 8/9: extractForTemplate shares extract()'s own HTTP-call helper (callModel),
    // but returns its own TemplateNarrativeExtractionDraft shape on failure - verified directly
    // under a true connection-refused condition, not just the HTTP-500 case already covered in
    // FamilyNarrativeExtractionServiceIntegrationTest.
    @Test
    void extractForTemplateReturnsADegradedDraftWhenTheLocalModelServiceIsUnreachable() {
        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
        assertThat(draft.answers()).isEmpty();
        assertThat(draft.outOfScopeFragments()).isEmpty();
    }
}
