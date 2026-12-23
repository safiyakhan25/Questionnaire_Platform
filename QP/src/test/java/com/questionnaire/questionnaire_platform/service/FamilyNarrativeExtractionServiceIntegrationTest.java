package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AnswerSubmitRequest;
import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberCreateRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberResponse;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.dto.TemplateNarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.RelationshipType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.exception.ResourceNotFoundException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Covers FamilyNarrativeExtractionService against a fake local Ollama stand-in - the real
// qwen2.5:7b model isn't installed in this environment, so this exercises the HTTP-call,
// schema-response-parsing and itemRef/scopeItemRef-resolution logic the same way
// PedigreeDiagramIntegrationTest covers the other local-HTTP-service integration (PedigreeDraw):
// a fake com.sun.net.httpserver.HttpServer plus @DynamicPropertySource overriding the base-url.
@SpringBootTest
@Transactional
class FamilyNarrativeExtractionServiceIntegrationTest {

    private static HttpServer fakeServer;
    private static volatile int responseStatus;
    private static volatile String responseBody;
    private static volatile String lastRequestBody;

    @DynamicPropertySource
    static void overrideBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        fakeServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeServer.createContext("/api/generate", exchange -> {
            lastRequestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeServer.start();
        registry.add("ai.extraction.ollama.base-url", () -> "http://localhost:" + fakeServer.getAddress().getPort());
    }

    @BeforeEach
    void resetFakeResponse() {
        responseStatus = 200;
        responseBody = "{\"response\":\"{}\"}";
    }

    @Autowired private FamilyNarrativeExtractionService extractionService;
    @Autowired private WorkflowService workflowService;
    @Autowired private TemplateService templateService;
    @Autowired private QuestionService questionService;
    @Autowired private AssessmentService assessmentService;
    @Autowired private FamilyMemberService familyMemberService;
    @Autowired private ObjectMapper objectMapper;

    private UUID sessionId;
    private UUID templateId;

    // Every extract() test below spells out structuredListAnswers/probandStructuredListAnswers
    // explicitly, even when empty - diseases (seeded below) is a BOTH-scope list-shape STRUCTURED
    // question, so the real response schema marks both fields required, and a real schema-
    // constrained model response would always include them.
    @BeforeEach
    void seedMinimalSession() {
        UUID workflowId = createWorkflow(workflowService, "NARRATIVE_EXTRACTION_TEST_WF", 1);
        templateId = createTemplate(templateService, workflowId, "NARRATIVE_EXTRACTION_TEST_TPL", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        createQuestion(questionService, templateId, "sibling_count", QuestionType.NUMBER, 2, null, null, null);
        createQuestion(questionService, templateId, "date_of_death", QuestionType.DATE, 8, null, null, null);
        createQuestion(questionService, templateId, "has_siblings", QuestionType.RADIO,
                3, objectMapper.readTree("[{\"label\":\"Yes\",\"value\":true},{\"label\":\"No\",\"value\":false}]"),
                null, null);
        createQuestion(questionService, templateId, "sex_assigned_at_birth", QuestionType.RADIO,
                4, objectMapper.readTree("[{\"label\":\"Male\",\"value\":\"MALE\"},{\"label\":\"Female\",\"value\":\"FEMALE\"}]"),
                null, null);
        // Mirrors the real seed data (033-seed-phase2-family-tree-content.yaml) exactly: a
        // social-identity vocabulary that a narrative's clinical-sex phrasing ("Female") doesn't
        // literally match.
        createQuestion(questionService, templateId, "gender_identity", QuestionType.RADIO,
                10, objectMapper.readTree("[{\"label\":\"Man\",\"value\":\"MAN\"},{\"label\":\"Woman\",\"value\":\"WOMAN\"},"
                        + "{\"label\":\"Nonbinary\",\"value\":\"NONBINARY\"},{\"label\":\"Unknown\",\"value\":\"UNKNOWN\"}]"),
                null, null);
        // Mirrors the real seed data exactly: options coded with "+"/"-" notation, never
        // spelled-out "positive"/"negative" words.
        createQuestion(questionService, templateId, "blood_type", QuestionType.RADIO,
                11, objectMapper.readTree("[{\"label\":\"A+\",\"value\":\"A_POSITIVE\"},{\"label\":\"A-\",\"value\":\"A_NEGATIVE\"},"
                        + "{\"label\":\"AB+\",\"value\":\"AB_POSITIVE\"},{\"label\":\"AB-\",\"value\":\"AB_NEGATIVE\"},"
                        + "{\"label\":\"Unknown\",\"value\":\"UNKNOWN\"}]"),
                null, null);
        createQuestion(questionService, templateId, "race", QuestionType.CHECKBOX, 5,
                objectMapper.readTree("[{\"label\":\"White\",\"value\":\"WHITE\"},{\"label\":\"Asian\",\"value\":\"ASIAN\"}]"),
                null, null);
        createQuestion(questionService, templateId, "ethnicity", QuestionType.CHECKBOX, 7,
                objectMapper.readTree("[{\"label\":\"Hispanic or Latino\",\"value\":\"HISPANIC_OR_LATINO\"},"
                        + "{\"label\":\"Not Hispanic or Latino\",\"value\":\"NOT_HISPANIC_OR_LATINO\"}]"),
                null, null);
        createQuestion(questionService, templateId, "gender_transition", QuestionType.STRUCTURED, 6, null, null, null,
                minimalStructuredFieldConfig());
        createQuestion(questionService, templateId, "diseases", QuestionType.STRUCTURED, 9, null, null, null,
                diseaseListFieldConfig());

        UUID probandOnlyTemplateId = createTemplate(
                templateService, workflowId, "NARRATIVE_EXTRACTION_PROBAND_ONLY_TPL", 2, null, SubjectScope.PROBAND_ONLY);
        createQuestion(questionService, probandOnlyTemplateId, "proband_only_fact", QuestionType.TEXT, 1, null, null, null);

        UUID familyOnlyTemplateId = createTemplate(
                templateService, workflowId, "NARRATIVE_EXTRACTION_FAMILY_ONLY_TPL", 3, null, SubjectScope.FAMILY_MEMBER_ONLY);
        createQuestion(questionService, familyOnlyTemplateId, "family_only_fact", QuestionType.TEXT, 1, null, null, null);

        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    private JsonNode minimalStructuredFieldConfig() {
        return objectMapper.readTree(
                "{\"shape\":\"object\",\"fields\":[{\"name\":\"note\",\"type\":\"TEXT\",\"label\":\"Note\",\"required\":false}]}");
    }

    private JsonNode diseaseListFieldConfig() {
        return objectMapper.readTree(
                "{\"shape\":\"list\",\"fields\":["
                        + "{\"name\":\"diseaseType\",\"type\":\"TEXT\",\"label\":\"Disease name\",\"required\":true},"
                        + "{\"name\":\"ageAtDiagnosis\",\"type\":\"NUMBER\",\"label\":\"Age at diagnosis\",\"required\":false}]}");
    }

    private void fakeModelResponse(String innerJson) {
        responseBody = objectMapper.writeValueAsString(Map.of("response", innerJson));
    }

    @Test
    void throwsResourceNotFoundWhenTheSessionDoesNotExist() {
        UUID unknownSessionId = UUID.randomUUID();

        assertThatThrownBy(() -> extractionService.extract(unknownSessionId, "Anything."))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(unknownSessionId.toString());
    }

    @Test
    void returnsAValidatedNonDegradedDraftWhenTheModelRespondsWithWellFormedOutput() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"first_name\",\"value\":\"Jane\"}],"
                + "\"probandStructuredListAnswers\":[],"
                + "\"familyMembers\":[{\"label\":\"my sister\",\"relationshipType\":\"SISTER\","
                + "\"maternalPaternalSide\":\"UNKNOWN\",\"scopeItemRef\":\"\",\"deceased\":false,"
                + "\"deceasedDateTime\":\"\",\"causeOfDeath\":\"\",\"structuredAnswers\":[],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[\"my brother\"]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have a sister and a brother.");

        assertThat(draft.degraded()).isFalse();
        assertThat(draft.degradedReason()).isNull();
        assertThat(draft.probandAnswers()).hasSize(1);
        assertThat(draft.probandAnswers().get(0).answerKey()).isEqualTo("first_name");
        assertThat(draft.probandAnswers().get(0).value().asString()).isEqualTo("Jane");
        assertThat(draft.familyMembers()).hasSize(1);
        assertThat(draft.familyMembers().get(0).itemRef()).isEqualTo("fm-1");
        assertThat(draft.familyMembers().get(0).scopeItemRef()).isNull();
        assertThat(draft.familyMembers().get(0).deceasedDateTime()).isNull();
        assertThat(draft.unmatchedFragments()).containsExactly("my brother");
    }

    @Test
    void assignsADraftLocalScopeReferenceWhenOneDraftedPersonIsRelativeToAnother() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my mother\",\"relationshipType\":\"MOTHER\",\"maternalPaternalSide\":\"UNKNOWN\","
                + "\"scopeItemRef\":\"\",\"deceased\":false,\"deceasedDateTime\":\"\",\"causeOfDeath\":\"\","
                + "\"structuredAnswers\":[],\"structuredListAnswers\":[]},"
                + "{\"label\":\"her mother\",\"relationshipType\":\"GRANDMOTHER\",\"maternalPaternalSide\":\"MATERNAL\","
                + "\"scopeItemRef\":\"1\",\"deceased\":false,\"deceasedDateTime\":\"\",\"causeOfDeath\":\"\","
                + "\"structuredAnswers\":[],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My mother, and her mother before her...");

        assertThat(draft.familyMembers()).hasSize(2);
        assertThat(draft.familyMembers().get(0).itemRef()).isEqualTo("fm-1");
        assertThat(draft.familyMembers().get(1).itemRef()).isEqualTo("fm-2");
        assertThat(draft.familyMembers().get(1).scopeItemRef()).isEqualTo(draft.familyMembers().get(0).itemRef());
    }

    @Test
    void ignoresAnOutOfRangeScopeItemRefRatherThanFailingTheWholeDraft() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my sister\",\"relationshipType\":\"SISTER\",\"maternalPaternalSide\":\"UNKNOWN\","
                + "\"scopeItemRef\":\"9\",\"deceased\":false,\"deceasedDateTime\":\"\",\"causeOfDeath\":\"\","
                + "\"structuredAnswers\":[],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have a sister.");

        assertThat(draft.degraded()).isFalse();
        assertThat(draft.familyMembers().get(0).scopeItemRef()).isNull();
    }

    @Test
    void wrapsStructuredAnswerValuesAndVitalStatusFields() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my sister\",\"relationshipType\":\"SISTER\",\"maternalPaternalSide\":\"UNKNOWN\","
                + "\"scopeItemRef\":\"\",\"deceased\":true,\"deceasedDateTime\":\"2020-01-01T00:00:00\","
                + "\"causeOfDeath\":\"cancer\",\"structuredAnswers\":["
                + "{\"answerKey\":\"sex_assigned_at_birth\",\"value\":\"FEMALE\"}],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My sister died of breast cancer.");

        var member = draft.familyMembers().get(0);
        assertThat(member.deceased()).isTrue();
        assertThat(member.deceasedDateTime()).isEqualTo("2020-01-01T00:00:00");
        assertThat(member.causeOfDeath()).isEqualTo("cancer");
        assertThat(member.structuredAnswers()).hasSize(1);
        assertThat(member.structuredAnswers().get(0).answerKey()).isEqualTo("sex_assigned_at_birth");
        assertThat(member.structuredAnswers().get(0).value().asString()).isEqualTo("FEMALE");
    }

    @Test
    void normalizesABareYearDeceasedDateTimeForAFamilyMemberIntoAFullIsoDateTime() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my father\",\"relationshipType\":\"FATHER\",\"maternalPaternalSide\":\"PATERNAL\","
                + "\"scopeItemRef\":\"\",\"deceased\":true,\"deceasedDateTime\":\"2015\","
                + "\"causeOfDeath\":\"heart attack\",\"structuredAnswers\":[],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My father died in 2015.");

        assertThat(draft.familyMembers().get(0).deceasedDateTime()).isEqualTo("2015-01-01T00:00:00");
    }

    @Test
    void normalizesAYearAndMonthDeceasedDateTimeForAFamilyMemberIntoAFullIsoDateTime() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my father\",\"relationshipType\":\"FATHER\",\"maternalPaternalSide\":\"PATERNAL\","
                + "\"scopeItemRef\":\"\",\"deceased\":true,\"deceasedDateTime\":\"2015-06\","
                + "\"causeOfDeath\":\"\",\"structuredAnswers\":[],\"structuredListAnswers\":[]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My father died in June 2015.");

        assertThat(draft.familyMembers().get(0).deceasedDateTime()).isEqualTo("2015-06-01T00:00:00");
    }

    @Test
    void normalizesABareYearProbandAnswerIntoAFullIsoDateTimeForADateQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"date_of_death\",\"value\":\"2015\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.probandAnswers().get(0).value().asString()).isEqualTo("2015-01-01T00:00:00");
    }

    @Test
    void coercesANaturalLanguageDateIntoAFullIsoDateTimeForADateQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"date_of_death\",\"value\":\"25 July 2005\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.probandAnswers().get(0).value().asString()).isEqualTo("2005-07-25T00:00:00");
    }

    @Test
    void includesSiblingVersusChildDisambiguationGuidanceInThePrompt() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":[],"
                + "\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        assertThat(lastRequestBody).contains("never SON/DAUGHTER");
    }

    @Test
    void coercesAStringNumberValueIntoARealNumberForANumberQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sibling_count\",\"value\":\"2\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have two siblings.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isNumber()).isTrue();
        assertThat(value.asInt()).isEqualTo(2);
    }

    @Test
    void leavesAnUnparsableNumberValueAsTextRatherThanFailingTheWholeDraft() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sibling_count\",\"value\":\"a couple\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have a couple of siblings.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("a couple");
    }

    @Test
    void coercesANumberValueWithATrailingUnitIntoARealNumberForANumberQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sibling_count\",\"value\":\"2 siblings\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have 2 siblings.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isNumber()).isTrue();
        assertThat(value.asInt()).isEqualTo(2);
    }

    @Test
    void coercesAStringBooleanValueIntoARealBooleanForABooleanOptionedRadioQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"has_siblings\",\"value\":\"true\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have siblings.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isBoolean()).isTrue();
        assertThat(value.asBoolean()).isTrue();
    }

    @Test
    void leavesAStringValueAsTextForAStringOptionedRadioQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sex_assigned_at_birth\",\"value\":\"MALE\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "He is male.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("MALE");
    }

    // The prompt only ever tells the model a field's answerKey, never its real option values, so a
    // real model's guess is phrased like the narrative itself ("female") rather than the stored
    // value ("FEMALE") - without matching against the question's own options this answer would be
    // rejected outright by AnswerValidator for not being one of the configured option values.
    @Test
    void coercesALabelGuessIntoTheRealOptionValueForAStringOptionedRadioQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sex_assigned_at_birth\",\"value\":\"female\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "She is female.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("FEMALE");
    }

    // gender_identity's own options are Man/Woman/Nonbinary/Unknown (a social-identity vocabulary)
    // - a narrative about this fact often uses clinical-sex terms instead ("Female"), which neither
    // exact nor substring matching bridges on its own.
    @Test
    void coercesAClinicalSexTermIntoTheRealOptionValueForAGenderIdentityQuestion() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"gender_identity\",\"value\":\"Female\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Her gender identity is female.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("WOMAN");
    }

    // blood_type's own options are coded "AB+"/"AB-"/... (never spelled-out "positive"/"negative")
    // - a narrative's own spelled-out phrasing doesn't match that notation literally.
    @Test
    void coercesASpelledOutBloodTypeIntoTheRealOptionValueUsingPlusMinusNotation() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"blood_type\",\"value\":\"AB positive\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Her blood type is AB positive.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("AB_POSITIVE");
    }

    @Test
    void leavesAStringOptionedRadioValueAsTextWhenItMatchesNoOption() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"sex_assigned_at_birth\",\"value\":\"unspecified\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Sex unspecified.");

        JsonNode value = draft.probandAnswers().get(0).value();
        assertThat(value.isString()).isTrue();
        assertThat(value.asString()).isEqualTo("unspecified");
    }

    @Test
    void returnsADegradedDraftWhenTheModelReturnsANonTwoHundredStatus() {
        responseStatus = 500;
        responseBody = "boom";

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
        assertThat(draft.probandAnswers()).isEmpty();
        assertThat(draft.familyMembers()).isEmpty();
        assertThat(draft.unmatchedFragments()).isEmpty();
    }

    @Test
    void returnsADegradedDraftWhenTheModelOutputIsNotValidJson() {
        fakeModelResponse("not json");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
    }

    // --- Field grounding/scoping (the whole-family narrative's own candidate fields) -----------

    // Before this fix, probandAnswers/structuredAnswers' answerKey was a bare unconstrained string
    // with no real field list in the prompt at all - the model had to guess DB field names freely,
    // which is the root cause of extracted facts never landing in a real field.
    @Test
    void includesTheRealFieldNamesForBothThePatientAndARelativeInThePrompt() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":[],"
                + "\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        assertThat(lastRequestBody).contains("Fields about the patient");
        assertThat(lastRequestBody).contains("Fields about a relative");
        assertThat(lastRequestBody).contains("first_name");
    }

    @Test
    void excludesAProbandOnlyFieldFromAFamilyMembersOwnStructuredAnswersSchema() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":[],"
                + "\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        JsonNode schema = objectMapper.readTree(lastRequestBody).path("format");
        JsonNode probandEnum = schema.path("properties").path("probandAnswers")
                .path("items").path("properties").path("answerKey").path("enum");
        JsonNode familyEnum = schema.path("properties").path("familyMembers").path("items")
                .path("properties").path("structuredAnswers").path("items")
                .path("properties").path("answerKey").path("enum");

        assertThat(probandEnum).extracting(JsonNode::asString).contains("proband_only_fact");
        assertThat(familyEnum).extracting(JsonNode::asString).doesNotContain("proband_only_fact");
    }

    @Test
    void excludesAFamilyMemberOnlyFieldFromTheProbandsOwnAnswersSchema() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":[],"
                + "\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        JsonNode schema = objectMapper.readTree(lastRequestBody).path("format");
        JsonNode probandEnum = schema.path("properties").path("probandAnswers")
                .path("items").path("properties").path("answerKey").path("enum");
        JsonNode familyEnum = schema.path("properties").path("familyMembers").path("items")
                .path("properties").path("structuredAnswers").path("items")
                .path("properties").path("answerKey").path("enum");

        assertThat(familyEnum).extracting(JsonNode::asString).contains("family_only_fact");
        assertThat(probandEnum).extracting(JsonNode::asString).doesNotContain("family_only_fact");
    }

    // Defensive, same reasoning as extractForTemplate's own candidateAnswerKeys filter: the schema
    // restricts the enum, but Ollama's schema-to-grammar conversion doesn't always hold a
    // constraint exactly, so a field outside this scope's own candidates must still be dropped here.
    @Test
    void dropsAProbandAnswerWhoseFieldIsOnlyActuallyApplicableToAFamilyMember() {
        fakeModelResponse("{\"probandAnswers\":[{\"answerKey\":\"family_only_fact\",\"value\":\"x\"}],"
                + "\"probandStructuredListAnswers\":[],\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.probandAnswers()).isEmpty();
    }

    // --- Repeatable (STRUCTURED, list-shape) facts: diseases ------------------------------------

    @Test
    void includesTheRepeatableDiseaseFieldAndItsSubFieldNamesInThePrompt() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":[],"
                + "\"unmatchedFragments\":[]}");

        extractionService.extract(sessionId, "Anything.");

        assertThat(lastRequestBody).contains("Repeatable facts about the patient");
        assertThat(lastRequestBody).contains("diseaseType");
        assertThat(lastRequestBody).contains("ageAtDiagnosis");
    }

    @Test
    void extractsARepeatableDiseaseFactForTheProbandIntoTheRealWriterExpectedShape() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":["
                + "{\"answerKey\":\"diseases\",\"entries\":[{\"diseaseType\":\"asthma\"}]}],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "I have asthma.");

        assertThat(draft.probandAnswers()).hasSize(1);
        var diseaseAnswer = draft.probandAnswers().get(0);
        assertThat(diseaseAnswer.answerKey()).isEqualTo("diseases");
        JsonNode entries = diseaseAnswer.value();
        assertThat(entries.isArray()).isTrue();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).path("diseaseType").asString()).isEqualTo("asthma");
        assertThat(entries.get(0).has("ageAtDiagnosis")).isFalse();
    }

    @Test
    void extractsARepeatableDiseaseFactForAFamilyMemberIntoTheRealWriterExpectedShape() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":[],\"familyMembers\":["
                + "{\"label\":\"my father\",\"relationshipType\":\"FATHER\",\"maternalPaternalSide\":\"PATERNAL\","
                + "\"scopeItemRef\":\"\",\"deceased\":false,\"deceasedDateTime\":\"\",\"causeOfDeath\":\"\","
                + "\"structuredAnswers\":[],\"structuredListAnswers\":["
                + "{\"answerKey\":\"diseases\",\"entries\":[{\"diseaseType\":\"diabetes\",\"ageAtDiagnosis\":\"50\"}]}]}],"
                + "\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "My father has diabetes, diagnosed at 50.");

        var member = draft.familyMembers().get(0);
        assertThat(member.structuredAnswers()).hasSize(1);
        var diseaseAnswer = member.structuredAnswers().get(0);
        assertThat(diseaseAnswer.answerKey()).isEqualTo("diseases");
        JsonNode entry = diseaseAnswer.value().get(0);
        assertThat(entry.path("diseaseType").asString()).isEqualTo("diabetes");
        assertThat(entry.path("ageAtDiagnosis").asInt()).isEqualTo(50);
    }

    @Test
    void leavesANonNumericAgeAtDiagnosisAsTextRatherThanFailingTheWholeDraft() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":["
                + "{\"answerKey\":\"diseases\",\"entries\":[{\"diseaseType\":\"diabetes\",\"ageAtDiagnosis\":\"fifty\"}]}],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Diabetes around fifty.");

        JsonNode entry = draft.probandAnswers().get(0).value().get(0);
        assertThat(entry.path("ageAtDiagnosis").isString()).isTrue();
        assertThat(entry.path("ageAtDiagnosis").asString()).isEqualTo("fifty");
    }

    // Submitting an empty array full-array-replaces (and so would silently wipe) anything already
    // recorded for this person if this narrative is ever re-run against an edited session - an
    // answerKey with no genuinely stated entry must be skipped entirely instead.
    @Test
    void dropsAStructuredListAnswerWithNoValidEntriesRatherThanSubmittingAnEmptyArray() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":["
                + "{\"answerKey\":\"diseases\",\"entries\":[]}],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Nothing to report.");

        assertThat(draft.probandAnswers()).isEmpty();
    }

    @Test
    void dropsAStructuredListAnswerWhoseAnswerKeyIsNotActuallyACandidateField() {
        fakeModelResponse("{\"probandAnswers\":[],\"probandStructuredListAnswers\":["
                + "{\"answerKey\":\"not_a_real_field\",\"entries\":[{\"diseaseType\":\"x\"}]}],"
                + "\"familyMembers\":[],\"unmatchedFragments\":[]}");

        NarrativeExtractionDraft draft = extractionService.extract(sessionId, "Anything.");

        assertThat(draft.probandAnswers()).isEmpty();
    }

    // --- extractForTemplate (Phase 2 Ticket 8) -----------------------------------------------

    @Test
    void extractForTemplateThrowsResourceNotFoundWhenTheSessionDoesNotExist() {
        UUID unknownSessionId = UUID.randomUUID();

        assertThatThrownBy(() -> extractionService.extractForTemplate(unknownSessionId, templateId, null, "Anything."))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void extractForTemplateThrowsResourceNotFoundWhenTheTemplateDoesNotExist() {
        UUID unknownTemplateId = UUID.randomUUID();

        assertThatThrownBy(() -> extractionService.extractForTemplate(sessionId, unknownTemplateId, null, "Anything."))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void extractsAnAnswerScopedToThisTemplatesOwnFieldsAndFlagsAnOutOfScopeFragment() {
        fakeModelResponse("{\"answers\":[{\"answerKey\":\"first_name\",\"value\":\"Jane\"}],"
                + "\"outOfScopeFragments\":[\"her mother is also unwell\"]}");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, templateId, null, "Her name is Jane. Her mother is also unwell.");

        assertThat(draft.degraded()).isFalse();
        assertThat(draft.answers()).hasSize(1);
        assertThat(draft.answers().get(0).answerKey()).isEqualTo("first_name");
        assertThat(draft.answers().get(0).value().asString()).isEqualTo("Jane");
        assertThat(draft.outOfScopeFragments()).containsExactly("her mother is also unwell");
    }

    @Test
    void excludesStructuredQuestionsFromTheCandidateFieldsSentToTheModel() {
        fakeModelResponse("{\"answers\":[],\"outOfScopeFragments\":[]}");

        extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(lastRequestBody).doesNotContain("gender_transition");
    }

    // Without the real option labels in the prompt, the model has no way to know that "Is this
    // person living or deceased?" expects literally "Living" or "Deceased" rather than a yes/no
    // answer - it previously guessed "No", which matched neither stored option value.
    @Test
    void includesEachRadioFieldsOwnOptionLabelsInThePrompt() {
        fakeModelResponse("{\"answers\":[],\"outOfScopeFragments\":[]}");

        extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(lastRequestBody).contains("Male, Female");
    }

    @Test
    void includesEachCheckboxFieldsOwnOptionLabelsInThePromptPhrasedAsMultiSelect() {
        fakeModelResponse("{\"answers\":[],\"outOfScopeFragments\":[]}");

        extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(lastRequestBody).contains("any that apply from: White, Asian");
    }

    @Test
    void coercesACheckboxAnswerIntoARealArrayWhenEveryPieceMatchesAnOption() {
        fakeModelResponse("{\"answers\":[{\"answerKey\":\"race\",\"value\":\"White, Asian\"}],\"outOfScopeFragments\":[]}");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, templateId, null, "She is white and Asian.");

        JsonNode value = draft.answers().get(0).value();
        assertThat(value.isArray()).isTrue();
        assertThat(value).extracting(JsonNode::asString).containsExactly("WHITE", "ASIAN");
    }

    @Test
    void coercesACheckboxAnswerUsingAnAbbreviatedPhraseThatOnlyPartiallyMatchesTheRealOptionLabel() {
        // Confirmed against the real local model (2026-12-11): it said "Hispanic", the real option
        // label is "Hispanic or Latino" - an exact match would have left this stuck as text forever.
        fakeModelResponse("{\"answers\":[{\"answerKey\":\"ethnicity\",\"value\":\"Hispanic\"}],\"outOfScopeFragments\":[]}");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, templateId, null, "She is Hispanic.");

        JsonNode value = draft.answers().get(0).value();
        assertThat(value.isArray()).isTrue();
        assertThat(value).extracting(JsonNode::asString).containsExactly("HISPANIC_OR_LATINO");
    }

    @Test
    void coercesARadioAnswerLabelGuessIntoTheRealOptionValueForATemplateField() {
        fakeModelResponse("{\"answers\":[{\"answerKey\":\"sex_assigned_at_birth\",\"value\":\"female\"}],\"outOfScopeFragments\":[]}");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, templateId, null, "She is female.");

        assertThat(draft.answers().get(0).value().asString()).isEqualTo("FEMALE");
    }

    @Test
    void leavesACheckboxAnswerAsTextWhenAPieceDoesNotMatchAnyOption() {
        fakeModelResponse("{\"answers\":[{\"answerKey\":\"race\",\"value\":\"White, Martian\"}],\"outOfScopeFragments\":[]}");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, templateId, null, "She is white and Martian.");

        assertThat(draft.answers().get(0).value().isString()).isTrue();
    }

    @Test
    void mentionsTheFamilyMembersOwnNameInThePromptRatherThanThePatientsWhenScopedToAFamilyMember() {
        fakeModelResponse("{\"answers\":[],\"outOfScopeFragments\":[]}");
        FamilyMemberResponse sister = familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.SISTER, MaternalPaternalSideType.UNKNOWN));
        assessmentService.submitAnswer(sessionId, new AnswerSubmitRequest(
                questionIdFor("first_name"), objectMapper.readTree("\"Alex\""), sister.id()));

        extractionService.extractForTemplate(sessionId, templateId, sister.id(), "Anything.");

        assertThat(lastRequestBody).contains("Alex");
    }

    @Test
    void doesNotCallTheModelAtAllWhenTheTemplateHasNoCandidateFields() {
        UUID structuredOnlyTemplateId = createTemplate(templateService, workflowIdFor(templateId),
                "STRUCTURED_ONLY_TPL", 99, null, SubjectScope.BOTH);
        createQuestion(questionService, structuredOnlyTemplateId, "twinship", QuestionType.STRUCTURED, 1, null, null, null,
                minimalStructuredFieldConfig());
        lastRequestBody = null;

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(
                sessionId, structuredOnlyTemplateId, null, "Something about twins.");

        assertThat(lastRequestBody).isNull();
        assertThat(draft.degraded()).isFalse();
        assertThat(draft.answers()).isEmpty();
        assertThat(draft.outOfScopeFragments()).containsExactly("Something about twins.");
    }

    @Test
    void extractForTemplateReturnsADegradedDraftWhenTheModelReturnsANonTwoHundredStatus() {
        responseStatus = 500;
        responseBody = "boom";

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
        assertThat(draft.answers()).isEmpty();
    }

    @Test
    void extractForTemplateReturnsADegradedDraftWhenTheModelOutputIsNotValidJson() {
        fakeModelResponse("not json");

        TemplateNarrativeExtractionDraft draft = extractionService.extractForTemplate(sessionId, templateId, null, "Anything.");

        assertThat(draft.degraded()).isTrue();
        assertThat(draft.degradedReason()).isNotBlank();
    }

    private UUID questionIdFor(String answerKey) {
        return questionService.getAllByTemplate(templateId).stream()
                .filter(q -> q.answerKey().equals(answerKey)).findFirst().orElseThrow().id();
    }

    private UUID workflowIdFor(UUID templateId) {
        return templateService.getById(templateId).workflowId();
    }
}
