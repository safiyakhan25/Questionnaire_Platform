package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// Covers the Bedrock provider path (ai.extraction.provider=bedrock) added alongside the existing
// local-Ollama one - a fake BedrockRuntimeClient bean stands in for the real AWS SDK client the
// same way the other FamilyNarrativeExtractionService*IntegrationTest classes stand in a fake
// Ollama HTTP server, so this never calls real AWS. Exercises the two new pieces of logic that are
// genuinely this service's own (not the SDK's): jsonNodeToDocument, building the tool's input
// schema from the real buildResponseSchema() output, and documentToJsonNode, turning the fake
// model's toolUse Document back into the same envelope shape callOllama already returns - so
// extract()'s own parsing/validation logic downstream never needed to change at all.
@SpringBootTest
@Transactional
class FamilyNarrativeExtractionBedrockIntegrationTest {

    @DynamicPropertySource
    static void useBedrockProvider(DynamicPropertyRegistry registry) {
        registry.add("ai.extraction.provider", () -> "bedrock");
    }

    @TestConfiguration
    static class FakeBedrockConfig {
        @Bean
        @Primary
        BedrockRuntimeClient fakeBedrockRuntimeClient() {
            return new FakeBedrockRuntimeClient();
        }
    }

    // Swapped out per test via converseHandler - lets each test decide what the "model" does
    // without needing its own Spring context (@DynamicPropertySource only runs once per class).
    static Function<ConverseRequest, ConverseResponse> converseHandler;

    private static final class FakeBedrockRuntimeClient implements BedrockRuntimeClient {
        @Override
        public ConverseResponse converse(ConverseRequest converseRequest) {
            return converseHandler.apply(converseRequest);
        }

        @Override
        public String serviceName() {
            return "bedrockruntime";
        }

        @Override
        public void close() {
        }
    }

    private static ConverseResponse converseResponseWithToolInput(Document input) {
        return ConverseResponse.builder()
                .output(ConverseOutput.builder()
                        .message(Message.builder()
                                .role(ConversationRole.ASSISTANT)
                                .content(ContentBlock.builder()
                                        .toolUse(ToolUseBlock.builder()
                                                .toolUseId("tool-1")
                                                .name("record_extraction")
                                                .input(input)
                                                .build())
                                        .build())
                                .build())
                        .build())
                .build();
    }

    @Autowired private FamilyNarrativeExtractionService extractionService;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;

    private UUID sessionId;

    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_BEDROCK_TEST_WF", 1);
        UUID templateId = createTemplate(
                templateService, workflowId, "NARRATIVE_EXTRACTION_BEDROCK_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    @Test
    void returnsAValidatedNonDegradedDraftWhenBedrockRespondsWithAToolCall() {
        Map<String, Document> probandAnswer = new LinkedHashMap<>();
        probandAnswer.put("answerKey", Document.fromString("first_name"));
        probandAnswer.put("value", Document.fromString("Jordan"));

        Map<String, Document> draft = new LinkedHashMap<>();
        draft.put("probandAnswers", Document.fromList(java.util.List.of(Document.fromMap(probandAnswer))));
        draft.put("probandStructuredListAnswers", Document.fromList(java.util.List.of()));
        draft.put("familyMembers", Document.fromList(java.util.List.of()));
        draft.put("unmatchedFragments", Document.fromList(java.util.List.of()));

        converseHandler = request -> converseResponseWithToolInput(Document.fromMap(draft));

        NarrativeExtractionDraft result = extractionService.extract(sessionId, "My name is Jordan.");

        assertThat(result.degraded()).isFalse();
        assertThat(result.probandAnswers()).hasSize(1);
        assertThat(result.probandAnswers().get(0).answerKey()).isEqualTo("first_name");
        assertThat(result.probandAnswers().get(0).value().asString()).isEqualTo("Jordan");
    }

    @Test
    void returnsADegradedDraftWhenBedrockTimesOut() {
        converseHandler = request -> {
            throw ApiCallTimeoutException.builder().message("call timed out").build();
        };

        NarrativeExtractionDraft result = extractionService.extract(sessionId, "Anything.");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).containsIgnoringCase("too long");
    }

    @Test
    void returnsADegradedDraftWhenBedrockIsUnreachable() {
        converseHandler = request -> {
            throw SdkClientException.create("connection refused");
        };

        NarrativeExtractionDraft result = extractionService.extract(sessionId, "Anything.");

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).containsIgnoringCase("not reachable");
    }
}
