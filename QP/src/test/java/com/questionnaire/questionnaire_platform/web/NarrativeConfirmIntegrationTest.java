package com.questionnaire.questionnaire_platform.web;

import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.service.AssessmentService;
import com.questionnaire.questionnaire_platform.service.QuestionService;
import com.questionnaire.questionnaire_platform.service.TemplateService;
import com.questionnaire.questionnaire_platform.service.WorkflowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Phase 2 Ticket 9: the /narrative-confirm endpoint's own wiring (request deserialization of a
// nested familyMembers/structuredAnswers payload, routing, response shape) through the real HTTP
// layer - NarrativeConfirmationServiceIntegrationTest already covers the orchestration logic
// itself (dependency order, auto-linking, partial failure, retry) by calling the service directly;
// this is about the controller/JSON boundary on top of it, the same division
// NarrativeExtractionIntegrationTest already draws for narrative-extraction.
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class NarrativeConfirmIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;
    @Autowired private ObjectMapper objectMapper;

    private UUID sessionId;

    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_CONFIRM_HTTP_TEST_WF", 1);
        UUID templateId = createTemplate(templateService, workflowId, "NARRATIVE_CONFIRM_HTTP_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest(null)).sessionId();
    }

    @Test
    void returns404WhenTheSessionDoesNotExist() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"probandAnswers\":[],\"familyMembers\":[]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void confirmsAProbandAnswerThroughTheRealHttpLayer() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"probandAnswers\":[{\"answerKey\":\"first_name\",\"value\":\"Jane\"}],\"familyMembers\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcomes", hasSize(1)))
                .andExpect(jsonPath("$.outcomes[0].itemRef", is("answer:first_name")))
                .andExpect(jsonPath("$.outcomes[0].status", is("SUCCESS")));
    }

    @Test
    void createsTwoFamilyMembersInDependencyOrderThroughTheRealHttpLayerRegardlessOfRequestOrder() throws Exception {
        // fm-2 (grandmother, scoped to fm-1) is listed BEFORE fm-1 (mother) in the JSON body -
        // proves the orchestrator resolves dependency order itself, not request order, even when
        // the payload arrives as real deserialized JSON rather than constructed records.
        String body = "{\"probandAnswers\":[],\"familyMembers\":["
                + "{\"itemRef\":\"fm-2\",\"label\":\"her mother\",\"relationshipType\":\"GRANDMOTHER\","
                + "\"maternalPaternalSide\":\"MATERNAL\",\"scopeItemRef\":\"fm-1\",\"deceased\":null,"
                + "\"deceasedDateTime\":null,\"causeOfDeath\":null,\"structuredAnswers\":[]},"
                + "{\"itemRef\":\"fm-1\",\"label\":\"my mother\",\"relationshipType\":\"MOTHER\","
                + "\"maternalPaternalSide\":\"UNKNOWN\",\"scopeItemRef\":null,\"deceased\":null,"
                + "\"deceasedDateTime\":null,\"causeOfDeath\":null,\"structuredAnswers\":[]}]}";

        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcomes", hasSize(2)))
                .andExpect(jsonPath("$.outcomes[?(@.itemRef=='fm-1')].status", is(java.util.List.of("SUCCESS"))))
                .andExpect(jsonPath("$.outcomes[?(@.itemRef=='fm-2')].status", is(java.util.List.of("SUCCESS"))));

        mockMvc.perform(get("/api/v1/assessment/{id}/family-members", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void retryingOnlyTheFailedFamilyMemberThroughTheRealHttpLayerDoesNotDuplicateTheSuccessfulOne() throws Exception {
        String firstAttempt = "{\"probandAnswers\":[],\"familyMembers\":["
                + "{\"itemRef\":\"fm-1\",\"label\":\"my mother\",\"relationshipType\":\"MOTHER\","
                + "\"maternalPaternalSide\":\"UNKNOWN\",\"scopeItemRef\":null,\"deceased\":null,"
                + "\"deceasedDateTime\":null,\"causeOfDeath\":null,\"structuredAnswers\":[]},"
                + "{\"itemRef\":\"fm-2\",\"label\":\"my other mother\",\"relationshipType\":\"MOTHER\","
                + "\"maternalPaternalSide\":\"UNKNOWN\",\"scopeItemRef\":null,\"deceased\":null,"
                + "\"deceasedDateTime\":null,\"causeOfDeath\":null,\"structuredAnswers\":[]}]}";

        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstAttempt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcomes[?(@.itemRef=='fm-1')].status", is(java.util.List.of("SUCCESS"))))
                .andExpect(jsonPath("$.outcomes[?(@.itemRef=='fm-2')].status", is(java.util.List.of("FAILED"))));

        String retry = "{\"probandAnswers\":[],\"familyMembers\":["
                + "{\"itemRef\":\"fm-2\",\"label\":\"my grandmother\",\"relationshipType\":\"GRANDMOTHER\","
                + "\"maternalPaternalSide\":\"UNKNOWN\",\"scopeItemRef\":null,\"deceased\":null,"
                + "\"deceasedDateTime\":null,\"causeOfDeath\":null,\"structuredAnswers\":[]}]}";

        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(retry))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcomes[0].status", is("SUCCESS")));

        mockMvc.perform(get("/api/v1/assessment/{id}/family-members", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }
}
