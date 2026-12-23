package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.ConfirmationItemOutcome;
import com.questionnaire.questionnaire_platform.dto.ConfirmationStatus;
import com.questionnaire.questionnaire_platform.dto.DraftFamilyMember;
import com.questionnaire.questionnaire_platform.dto.DraftStructuredAnswer;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberCreateRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberResponse;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmationResult;
import com.questionnaire.questionnaire_platform.dto.TemplateAnswersConfirmRequest;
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

import java.util.List;
import java.util.UUID;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Phase 2 Ticket 6: NarrativeConfirmationService / POST /{sessionId}/narrative-confirm.
@SpringBootTest
@Transactional
class NarrativeConfirmationServiceIntegrationTest {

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
    private ParentChildRelationshipService parentChildRelationshipService;
    @Autowired
    private PartnerRelationshipService partnerRelationshipService;
    @Autowired
    private NarrativeConfirmationService narrativeConfirmationService;
    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void seedWorkflow() {
        UUID workflowId = createWorkflow(workflowService, "TEST_WF", 1);
        UUID basicTemplateId = createTemplate(templateService, workflowId, "BASIC", 1, null, SubjectScope.BOTH);
        createQuestion(questionService, basicTemplateId, "first_name", QuestionType.TEXT, 1, null, null, null);
        createQuestion(questionService, basicTemplateId, "deceased", QuestionType.RADIO, 2, null, null, null);
        createQuestion(questionService, basicTemplateId, "deceased_date_time", QuestionType.DATE, 3, null, null, null);
        createQuestion(questionService, basicTemplateId, "cause_of_death", QuestionType.TEXT, 4, null, null, null);
        createQuestion(questionService, basicTemplateId, "age", QuestionType.NUMBER, 5, null, null, null);
        createQuestion(questionService, basicTemplateId, "gender_identity", QuestionType.RADIO, 6,
                objectMapper.readTree("[{\"label\":\"Man\",\"value\":\"MAN\"},{\"label\":\"Woman\",\"value\":\"WOMAN\"}]"),
                null, null);
        // A later template, never reached by either subject's own forward walk in these tests -
        // proves a confirmed answer isn't blocked by submitAnswer's own current-template check.
        UUID medicalTemplateId = createTemplate(templateService, workflowId, "MEDICAL", 2, null, SubjectScope.BOTH);
        createQuestion(questionService, medicalTemplateId, "disease_note", QuestionType.TEXT, 1, null, null, null);
    }

    private UUID startSession() {
        return assessmentService.start(new AssessmentStartRequest(null)).sessionId();
    }

    private DraftFamilyMember member(String itemRef, RelationshipType type, String scopeItemRef) {
        return new DraftFamilyMember(itemRef, "label", type, MaternalPaternalSideType.MATERNAL, scopeItemRef,
                null, null, null, List.of());
    }

    @Test
    void sessionNotFoundThrows() {
        assertThatThrownBy(() -> narrativeConfirmationService.confirm(UUID.randomUUID(),
                new NarrativeConfirmRequest(List.of(), List.of())))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void probandAnswersAreAppliedEvenForAQuestionInATemplateNotYetReached() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("first_name", objectMapper.readTree("\"Jordan\"")),
                        new DraftStructuredAnswer("disease_note", objectMapper.readTree("\"asthma\""))),
                List.of()));

        assertThat(result.outcomes()).hasSize(2);
        assertThat(result.outcomes()).allSatisfy(o -> assertThat(o.status()).isEqualTo(ConfirmationStatus.SUCCESS));
    }

    @Test
    void unknownAnswerKeyProducesAFailedOutcomeNotAnException() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("no_such_answer_key", objectMapper.readTree("\"x\""))), List.of()));

        assertThat(result.outcomes()).hasSize(1);
        ConfirmationItemOutcome outcome = result.outcomes().get(0);
        assertThat(outcome.status()).isEqualTo(ConfirmationStatus.FAILED);
        assertThat(outcome.reason()).contains("no_such_answer_key");
    }

    @Test
    void familyMembersAreCreatedInDependencyOrderRegardlessOfRequestOrder() {
        UUID sessionId = startSession();
        // Listed out of dependency order on purpose: fm-2 (grandmother) depends on fm-1 (mother),
        // but fm-2 appears first in the request.
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(),
                List.of(member("fm-2", RelationshipType.MOTHER, "fm-1"),
                        member("fm-1", RelationshipType.MOTHER, null))));

        assertThat(result.outcomes()).hasSize(2);
        ConfirmationItemOutcome motherOutcome = outcomeFor(result, "fm-1");
        ConfirmationItemOutcome grandmotherOutcome = outcomeFor(result, "fm-2");
        assertThat(motherOutcome.status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(grandmotherOutcome.status()).isEqualTo(ConfirmationStatus.SUCCESS);

        FamilyMemberResponse grandmother = familyMemberService.getById(sessionId, grandmotherOutcome.createdId());
        assertThat(grandmother.roles()).hasSize(1);
        assertThat(grandmother.roles().get(0).scopeId()).isEqualTo(motherOutcome.createdId());
    }

    @Test
    void anItemThatDependsOnAFailedFamilyMemberIsSkippedAndMarkedFailedNotAttempted() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(),
                List.of(member("fm-1", RelationshipType.MOTHER, "fm-nonexistent"))));

        assertThat(result.outcomes()).hasSize(1);
        assertThat(result.outcomes().get(0).status()).isEqualTo(ConfirmationStatus.FAILED);
        assertThat(familyMemberService.getAll(sessionId)).isEmpty();
    }

    @Test
    void autoLinkedParentEdgesAreNotDuplicatedByAnExplicitRelationshipCall() {
        UUID sessionId = startSession();
        narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(),
                List.of(member("fm-1", RelationshipType.MOTHER, null),
                        member("fm-2", RelationshipType.FATHER, null))));

        // FamilyMemberService.create() auto-links mother+father as partners the moment both exist
        // under the same scope - exactly once, never duplicated by a separate explicit call.
        assertThat(partnerRelationshipService.getAll(sessionId)).hasSize(1);
    }

    @Test
    void siblingTypeOutsideTheAutoLinkSetGetsOnlyARoleNoRelationshipEdge() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(), List.of(member("fm-1", RelationshipType.BROTHER, null))));

        assertThat(outcomeFor(result, "fm-1").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(parentChildRelationshipService.getAll(sessionId)).isEmpty();
        assertThat(partnerRelationshipService.getAll(sessionId)).isEmpty();
        FamilyMemberResponse brother = familyMemberService.getById(sessionId, outcomeFor(result, "fm-1").createdId());
        assertThat(brother.roles()).extracting(r -> r.relationshipType()).containsExactly(RelationshipType.BROTHER);
    }

    @Test
    void duplicateSingularRelationshipFailsButIndependentItemsStillPersist() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(),
                List.of(member("fm-1", RelationshipType.MOTHER, null),
                        member("fm-2", RelationshipType.MOTHER, null),
                        member("fm-3", RelationshipType.BROTHER, null))));

        assertThat(outcomeFor(result, "fm-1").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(outcomeFor(result, "fm-2").status()).isEqualTo(ConfirmationStatus.FAILED);
        assertThat(outcomeFor(result, "fm-3").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(familyMemberService.getAll(sessionId)).hasSize(2);
    }

    @Test
    void retryingOnlyTheFailedItemDoesNotDuplicateTheSuccessfulOne() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult first = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(),
                List.of(member("fm-1", RelationshipType.MOTHER, null),
                        member("fm-2", RelationshipType.MOTHER, null))));
        assertThat(outcomeFor(first, "fm-2").status()).isEqualTo(ConfirmationStatus.FAILED);

        // Retry resends only the failed item, corrected to a type that isn't a duplicate.
        NarrativeConfirmationResult retry = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(), List.of(member("fm-2", RelationshipType.GRANDMOTHER, null))));
        assertThat(outcomeFor(retry, "fm-2").status()).isEqualTo(ConfirmationStatus.SUCCESS);

        assertThat(familyMemberService.getAll(sessionId)).hasSize(2);
    }

    @Test
    void retryCanReferenceAFamilyMemberThatAlreadySucceededByItsRealPersistedId() {
        UUID sessionId = startSession();
        NarrativeConfirmationResult first = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(), List.of(member("fm-1", RelationshipType.MOTHER, null))));
        UUID motherId = outcomeFor(first, "fm-1").createdId();

        // A second batch (e.g. a later per-template narrative box) scopes a new relative to that
        // already-persisted mother, by her real id rather than a same-request itemRef.
        NarrativeConfirmationResult second = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(), List.of(member("fm-2", RelationshipType.MOTHER, motherId.toString()))));

        assertThat(outcomeFor(second, "fm-2").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        FamilyMemberResponse grandmother = familyMemberService.getById(sessionId, outcomeFor(second, "fm-2").createdId());
        assertThat(grandmother.roles().get(0).scopeId()).isEqualTo(motherId);
    }

    @Test
    void vitalStatusAndStructuredAnswersArePersistedForANewFamilyMember() {
        UUID sessionId = startSession();
        DraftFamilyMember brother = new DraftFamilyMember("fm-1", "label", RelationshipType.BROTHER,
                MaternalPaternalSideType.UNKNOWN, null, true, "2020-05-01T00:00:00", "Heart failure",
                List.of(new DraftStructuredAnswer("first_name", objectMapper.readTree("\"Sam\""))));

        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId,
                new NarrativeConfirmRequest(List.of(), List.of(brother)));

        assertThat(outcomeFor(result, "fm-1").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(outcomeFor(result, "fm-1:deceased").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(outcomeFor(result, "fm-1:deceased_date_time").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(outcomeFor(result, "fm-1:cause_of_death").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(outcomeFor(result, "fm-1:first_name").status()).isEqualTo(ConfirmationStatus.SUCCESS);

        FamilyMemberResponse created = familyMemberService.getById(sessionId, outcomeFor(result, "fm-1").createdId());
        assertThat(created.deceased()).isTrue();
        assertThat(created.firstName()).isEqualTo("Sam");
    }

    // The draft value replayed here is exactly what a patient's browser still holds after an earlier
    // confirm call reported it "Failed" (NarrativeReviewPage's "Retry failed items" resends it
    // completely unchanged) - confirm() is the only method either the first attempt or a retry ever
    // calls, so a raw string value that AnswerValidator would otherwise reject outright must be
    // re-coerced here, not only once at the narrative's original extraction, or a retry could never
    // succeed no matter how many times the patient clicked it.
    @Test
    void confirmCoercesANaturalLanguageDateStringForADateQuestionJustLikeARetryWould() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("deceased_date_time", objectMapper.readTree("\"25 July 2005\""))),
                List.of()));

        assertThat(outcomeFor(result, "answer:deceased_date_time").status()).isEqualTo(ConfirmationStatus.SUCCESS);
    }

    @Test
    void confirmCoercesANumberWithATrailingUnitForANumberQuestionJustLikeARetryWould() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("age", objectMapper.readTree("\"20 years\""))),
                List.of()));

        assertThat(outcomeFor(result, "answer:age").status()).isEqualTo(ConfirmationStatus.SUCCESS);
    }

    @Test
    void confirmCoercesAClinicalSexTermForARadioQuestionJustLikeARetryWould() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("gender_identity", objectMapper.readTree("\"Female\""))),
                List.of()));

        assertThat(outcomeFor(result, "answer:gender_identity").status()).isEqualTo(ConfirmationStatus.SUCCESS);
    }

    // A value that already arrived as a real JSON type (not a string) - because an earlier call in
    // this same request already coerced it, or because the patient edited it through a proper form
    // control - must be left exactly alone: re-running string coercion on an already-real number
    // isn't meaningful, and coerceValueIfString's own node-type guard is what this proves.
    @Test
    void confirmLeavesAnAlreadyNumericValueUnchanged() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirm(sessionId, new NarrativeConfirmRequest(
                List.of(new DraftStructuredAnswer("age", objectMapper.readTree("20"))),
                List.of()));

        assertThat(outcomeFor(result, "answer:age").status()).isEqualTo(ConfirmationStatus.SUCCESS);
    }

    private ConfirmationItemOutcome outcomeFor(NarrativeConfirmationResult result, String itemRef) {
        return result.outcomes().stream().filter(o -> o.itemRef().equals(itemRef)).findFirst()
                .orElseThrow(() -> new AssertionError("No outcome for itemRef " + itemRef));
    }

    // --- confirmAnswersOnly (Phase 2 Ticket 8) -----------------------------------------------

    @Test
    void confirmAnswersOnlySessionNotFoundThrows() {
        assertThatThrownBy(() -> narrativeConfirmationService.confirmAnswersOnly(UUID.randomUUID(),
                new TemplateAnswersConfirmRequest(null, List.of())))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void confirmAnswersOnlyAppliesAnAnswerToTheProbandWhenNoFamilyMemberIdIsGiven() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirmAnswersOnly(sessionId,
                new TemplateAnswersConfirmRequest(null,
                        List.of(new DraftStructuredAnswer("first_name", objectMapper.readTree("\"Jordan\"")))));

        assertThat(outcomeFor(result, "answer:first_name").status()).isEqualTo(ConfirmationStatus.SUCCESS);
    }

    @Test
    void confirmAnswersOnlyAppliesAnAnswerToAnExistingFamilyMemberWithoutCreatingOne() {
        UUID sessionId = startSession();
        FamilyMemberResponse sister = familyMemberService.create(sessionId,
                new FamilyMemberCreateRequest(RelationshipType.SISTER, MaternalPaternalSideType.UNKNOWN));

        NarrativeConfirmationResult result = narrativeConfirmationService.confirmAnswersOnly(sessionId,
                new TemplateAnswersConfirmRequest(sister.id(),
                        List.of(new DraftStructuredAnswer("first_name", objectMapper.readTree("\"Alex\"")))));

        assertThat(outcomeFor(result, "answer:first_name").status()).isEqualTo(ConfirmationStatus.SUCCESS);
        assertThat(familyMemberService.getById(sessionId, sister.id()).firstName()).isEqualTo("Alex");
        assertThat(familyMemberService.getAll(sessionId)).hasSize(1);
    }

    @Test
    void confirmAnswersOnlyReportsAnUnknownAnswerKeyAsFailedNotAnException() {
        UUID sessionId = startSession();

        NarrativeConfirmationResult result = narrativeConfirmationService.confirmAnswersOnly(sessionId,
                new TemplateAnswersConfirmRequest(null,
                        List.of(new DraftStructuredAnswer("no_such_answer_key", objectMapper.readTree("\"x\"")))));

        assertThat(outcomeFor(result, "answer:no_such_answer_key").status()).isEqualTo(ConfirmationStatus.FAILED);
    }
}
