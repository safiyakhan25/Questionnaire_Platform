package com.questionnaire.questionnaire_platform.web;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.service.AssessmentService;
import com.questionnaire.questionnaire_platform.service.QuestionService;
import com.questionnaire.questionnaire_platform.service.TemplateService;
import com.questionnaire.questionnaire_platform.service.WorkflowService;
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
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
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

// Covers the /narrative-extraction endpoint's own wiring (validation, 404, and the 200-even-when-
// degraded contract) through MockMvc, against the same kind of fake local-model stand-in as
// FamilyNarrativeExtractionServiceIntegrationTest - that class covers the extraction/parsing logic
// itself, this one is about the controller/validation layer on top of it.
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class NarrativeExtractionIntegrationTest {

    private static HttpServer fakeServer;
    private static volatile int responseStatus;
    private static volatile String responseBody;

    @DynamicPropertySource
    static void overrideBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/api/generate", exchange -> {
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.extraction.ollama.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;
    @Autowired private ObjectMapper objectMapper;

    private UUID sessionId;

    @BeforeEach
    void resetFakeResponse() {
        responseStatus = 200;
        responseBody = objectMapper.writeValueAsString(
                Map.of("response", "{\"probandAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}"));
    }

    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_HTTP_TEST_WF", 1);
        UUID templateId = createTemplate(templateService, workflowId, "NARRATIVE_EXTRACTION_HTTP_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    @Test
    void returnsTheExtractedDraftForAValidNarrative() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-extraction", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"I have a sister.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.degraded", is(false)));
    }

    @Test
    void returns400WhenTheNarrativeIsBlank() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-extraction", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void returns404WhenTheSessionDoesNotExist() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-extraction", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"I have a sister.\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void returnsADegradedDraftWith200WhenTheLocalModelReturnsAnError() throws Exception {
        responseStatus = 500;
        responseBody = "boom";

        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-extraction", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"I have a sister.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.degraded", is(true)));
    }

    // --- /templates/{templateId}/narrative-extraction and /narrative-confirm-answers (Ticket 8) -

    @Test
    void templateNarrativeExtractionReturnsTheDraftForAValidNarrative() throws Exception {
        responseBody = objectMapper.writeValueAsString(
                Map.of("response", "{\"answers\":[],\"outOfScopeFragments\":[]}"));

        mockMvc.perform(post("/api/v1/assessment/{id}/templates/{templateId}/narrative-extraction", sessionId, currentTemplate().path("templateId").asString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"Her name is Jane.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.degraded", is(false)));
    }

    @Test
    void templateNarrativeExtractionReturns404ForAnUnknownTemplate() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/templates/{templateId}/narrative-extraction", sessionId, UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"narrative\":\"Anything.\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void narrativeConfirmAnswersAppliesAnAnswerToTheProband() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm-answers", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"familyMemberId\":null,\"answers\":[{\"answerKey\":\"first_name\",\"value\":\"Jane\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcomes[0].itemRef", is("answer:first_name")))
                .andExpect(jsonPath("$.outcomes[0].status", is("SUCCESS")));
    }

    // Phase 2 Ticket 8/9: "answers-only" is a property of TemplateAnswersConfirmRequest's own
    // shape (no familyMembers field exists on it at all) - this proves that guarantee holds even
    // against a malformed/malicious request that tries to smuggle one in, not just that a
    // well-formed request never asks for one.
    @Test
    void narrativeConfirmAnswersNeverCreatesAFamilyMemberEvenIfOneIsSmuggledIntoTheRequestBody() throws Exception {
        mockMvc.perform(post("/api/v1/assessment/{id}/narrative-confirm-answers", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"familyMemberId\":null,\"answers\":[],"
                                + "\"familyMembers\":[{\"itemRef\":\"fm-1\",\"relationshipType\":\"MOTHER\",\"maternalPaternalSide\":\"UNKNOWN\"}]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/assessment/{id}/family-members", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    private tools.jackson.databind.JsonNode currentTemplate() throws Exception {
        String body = mockMvc.perform(get("/api/v1/assessment/{id}/current-template", sessionId))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }
}
