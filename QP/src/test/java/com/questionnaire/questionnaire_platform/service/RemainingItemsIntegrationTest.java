package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AnswerSubmitRequest;
import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberCreateRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberResponse;
import com.questionnaire.questionnaire_platform.dto.RemainingItemsResponse;
import com.questionnaire.questionnaire_platform.dto.RemainingQuestionView;
import com.questionnaire.questionnaire_platform.dto.SubjectRemainingItems;
import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.RelationshipType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Covers AssessmentService.remainingItems() (Phase 2 Ticket 1 "remaining questions" summary): a
// position-independent scan of every applicable template per subject, listing every unanswered
// question (mandatory and optional) with a per-subject completion percentage. Rolled back after
// each test.
@SpringBootTest
@Transactional
class RemainingItemsIntegrationTest {

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private TemplateService templateService;
    @Autowired
    private QuestionService questionService;
    @Autowired
    private AssessmentService assessmentService;
    @Autowired
    private FamilyMemberService familyMemberService;
    @Autowired
    private ObjectMapper objectMapper;

    private UUID workflowId;
    private UUID basicTemplateId;
    private UUID firstNameQuestionId;
    private UUID familyInfoTemplateId;

    // BASIC (PROBAND_ONLY) has exactly one required question, so the proband always has at least
    // one mandatory item by default. FAMILY_INFO (FAMILY_MEMBER_ONLY) starts with zero questions -
    // the baseline "no required questions" case for any freshly-added family member - tests that
    // need a required family-member question add it locally, same convention as
    // AssessmentFlowIntegrationTest.
    @BeforeEach
    void seedWorkflow() {
        workflowId = createWorkflow(workflowService, "RI_WF", 1);
        basicTemplateId = createTemplate(templateService, workflowId, "BASIC", 1, null, SubjectScope.PROBAND_ONLY);
        firstNameQuestionId = createQuestion(questionService, basicTemplateId, "first_name", QuestionType.TEXT, 1,
                null, objectMapper.readTree("{\"required\":true}"), null);

        familyInfoTemplateId = createTemplate(templateService, workflowId, "FAMILY_INFO", 2, null, SubjectScope.FAMILY_MEMBER_ONLY);
    }

    private UUID startSession() {
        return assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    private void answer(UUID sessionId, UUID questionId, String jsonValue) {
        assessmentService.submitAnswer(sessionId, new AnswerSubmitRequest(questionId, objectMapper.readTree(jsonValue), null));
    }

    private SubjectRemainingItems probandOf(RemainingItemsResponse response) {
        return response.subjects().stream().filter(s -> s.familyMemberId() == null).findFirst().orElseThrow();
    }

    @Test
    void returns404ForAnUnknownSession() {
        assertThatThrownBy(() -> assessmentService.remainingItems(UUID.randomUUID()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void listsTheProbandsOwnMissingRequiredQuestion() {
        UUID sessionId = startSession();
        // first_name left unanswered

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems proband = probandOf(result);
        assertThat(proband.remaining()).extracting(RemainingQuestionView::answerKey).contains("first_name");
        assertThat(proband.remaining()).filteredOn(q -> q.answerKey().equals("first_name"))
                .extracting(RemainingQuestionView::required).containsExactly(true);
        assertThat(proband.answeredMandatoryCount()).isZero();
        assertThat(proband.totalMandatoryCount()).isEqualTo(1);
    }

    @Test
    void listsAFamilyMemberWhosePassHasNotStartedYetWithTheirFirstApplicableTemplate() {
        createQuestion(questionService, familyInfoTemplateId, "family_first_name", QuestionType.TEXT, 1,
                null, objectMapper.readTree("{\"required\":true}"), null);

        UUID sessionId = startSession();
        FamilyMemberResponse mother = familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL));
        // Deliberately never calling currentTemplate/nextTemplate for her - her pass hasn't started.

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems member = result.subjects().stream()
                .filter(s -> mother.id().equals(s.familyMemberId())).findFirst().orElseThrow();
        assertThat(member.remaining()).extracting(RemainingQuestionView::templateCode).contains("FAMILY_INFO");
    }

    // Narrative-extracted family members routinely have no name (Phase 2 Ticket 4/6 doesn't
    // reliably populate firstName/lastName) - without the relationship type in the placeholder,
    // several "Unnamed - added <date>" entries in this list are indistinguishable, and a patient
    // clicking "Go" on one risks attaching an answer to the wrong person entirely.
    @Test
    void labelsAnUnnamedFamilyMemberWithTheirRelationshipTypeSoSeveralUnnamedOnesStayDistinguishable() {
        UUID sessionId = startSession();
        FamilyMemberResponse brother = familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.BROTHER, MaternalPaternalSideType.UNKNOWN));

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems member = result.subjects().stream()
                .filter(s -> brother.id().equals(s.familyMemberId())).findFirst().orElseThrow();
        assertThat(member.subjectLabel()).startsWith("Unnamed").contains("BROTHER");
    }

    @Test
    void listsAnUnansweredOptionalQuestionAsNotRequiredWithoutAffectingMandatoryCounts() {
        createQuestion(questionService, basicTemplateId, "middle_name", QuestionType.TEXT, 2,
                null, objectMapper.readTree("{\"required\":false}"), null);

        UUID sessionId = startSession();
        answer(sessionId, firstNameQuestionId, "\"Safiya\"");
        // middle_name (optional) left unanswered

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems proband = probandOf(result);
        assertThat(proband.remaining()).extracting(RemainingQuestionView::answerKey).containsExactly("middle_name");
        assertThat(proband.remaining()).extracting(RemainingQuestionView::required).containsExactly(false);
        // an unanswered optional question never counts toward mandatory totals or blocks completion
        assertThat(proband.totalMandatoryCount()).isEqualTo(1);
        assertThat(proband.answeredMandatoryCount()).isEqualTo(1);
        assertThat(proband.completionPercentage()).isEqualTo(100);
    }

    @Test
    void aStructuredQuestionAppearsAsOptionalAndNeverContributesToMandatoryCounts() {
        createQuestion(questionService, basicTemplateId, "disease_info", QuestionType.STRUCTURED, 2,
                null, null, null, objectMapper.readTree("""
                        {"shape":"list","fields":[
                          {"name":"diseaseType","label":"Disease name","type":"TEXT","required":true}
                        ]}"""));

        UUID sessionId = startSession();
        // first_name left unanswered, disease_info (STRUCTURED, no validation) never answered either

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems proband = probandOf(result);
        assertThat(proband.remaining()).extracting(RemainingQuestionView::answerKey)
                .containsExactlyInAnyOrder("first_name", "disease_info");
        assertThat(proband.remaining()).filteredOn(q -> q.answerKey().equals("disease_info"))
                .extracting(RemainingQuestionView::required).containsExactly(false);
        // the STRUCTURED question never contributes a mandatory count, even though it's still
        // listed (as optional) because it's unanswered
        assertThat(proband.totalMandatoryCount()).isEqualTo(1);
    }

    @Test
    void aFullyAnsweredSessionHasNoRemainingItemsAndFullCompletionForEverySubject() {
        UUID sessionId = startSession();
        answer(sessionId, firstNameQuestionId, "\"Safiya\"");
        familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL));
        // the family member's only applicable template (FAMILY_INFO) has zero questions by default,
        // so she's trivially "complete" too (totalMandatoryCount == 0)

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        assertThat(result.subjects()).allSatisfy(s -> {
            assertThat(s.remaining()).isEmpty();
            if (s.totalMandatoryCount() > 0) {
                assertThat(s.completionPercentage()).isEqualTo(100);
            }
        });
    }

    @Test
    void reportsNoRequiredQuestionsRatherThanDividingByZeroWhenASubjectHasNoApplicableMandatoryQuestions() {
        UUID sessionId = startSession();
        FamilyMemberResponse mother = familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL));
        // FAMILY_INFO has zero questions by default - mother has no applicable mandatory questions at all

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems member = result.subjects().stream()
                .filter(s -> mother.id().equals(s.familyMemberId())).findFirst().orElseThrow();
        assertThat(member.totalMandatoryCount()).isZero();
        assertThat(member.completionPercentage()).isNull();
    }

    @Test
    void excludesAQuestionWhoseVisibilityRuleEvaluatesToFalse() {
        createQuestion(questionService, basicTemplateId, "hidden_question", QuestionType.TEXT, 2,
                null, objectMapper.readTree("{\"required\":true}"),
                objectMapper.readTree("{\"==\":[{\"var\":\"gender_identity\"},\"NONBINARY\"]}"));

        UUID sessionId = startSession();
        // the proband's gender_identity fact is null by default, so the rule above is false

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems proband = probandOf(result);
        assertThat(proband.remaining()).extracting(RemainingQuestionView::answerKey).doesNotContain("hidden_question");
        // hidden - a required-but-invisible question must not inflate the mandatory total either
        assertThat(proband.totalMandatoryCount()).isEqualTo(1);
    }

    @Test
    void aQuestionBecomesApplicableOnlyAfterAnEarlierAnswerChangesTheFactItDependsOn() {
        UUID genderIdentityQuestionId = createQuestion(questionService, basicTemplateId, "gender_identity", QuestionType.TEXT, 2,
                null, objectMapper.readTree("{\"required\":false}"), null);
        createQuestion(questionService, basicTemplateId, "hidden_question", QuestionType.TEXT, 3,
                null, objectMapper.readTree("{\"required\":true}"),
                objectMapper.readTree("{\"==\":[{\"var\":\"gender_identity\"},\"NONBINARY\"]}"));

        UUID sessionId = startSession();
        answer(sessionId, firstNameQuestionId, "\"Safiya\"");

        RemainingItemsResponse before = assessmentService.remainingItems(sessionId);
        assertThat(probandOf(before).remaining()).extracting(RemainingQuestionView::answerKey).doesNotContain("hidden_question");
        assertThat(probandOf(before).totalMandatoryCount()).isEqualTo(1);

        answer(sessionId, genderIdentityQuestionId, "\"NONBINARY\"");

        RemainingItemsResponse after = assessmentService.remainingItems(sessionId);
        SubjectRemainingItems proband = probandOf(after);
        assertThat(proband.remaining()).extracting(RemainingQuestionView::answerKey).contains("hidden_question");
        assertThat(proband.totalMandatoryCount()).isEqualTo(2);
        assertThat(proband.answeredMandatoryCount()).isEqualTo(1);
    }

    @Test
    void completionPercentageReflectsAnsweredOverTotalAcrossAllApplicableTemplatesNotJustOne() {
        UUID secondTemplateId = createTemplate(templateService, workflowId, "SECOND", 3, null, SubjectScope.PROBAND_ONLY);
        UUID secondRequiredQuestionId = createQuestion(questionService, secondTemplateId, "second_required", QuestionType.TEXT, 1,
                null, objectMapper.readTree("{\"required\":true}"), null);

        UUID sessionId = startSession();
        answer(sessionId, firstNameQuestionId, "\"Safiya\"");
        // second_required (on a different, equally-applicable PROBAND_ONLY template) left unanswered
        assertThat(secondRequiredQuestionId).isNotNull();

        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);

        SubjectRemainingItems proband = probandOf(result);
        assertThat(proband.answeredMandatoryCount()).isEqualTo(1);
        assertThat(proband.totalMandatoryCount()).isEqualTo(2);
        assertThat(proband.completionPercentage()).isEqualTo(50);
    }
}
