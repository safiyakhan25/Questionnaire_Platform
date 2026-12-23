package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.ConfirmationItemOutcome;
import com.questionnaire.questionnaire_platform.dto.ConfirmationStatus;
import com.questionnaire.questionnaire_platform.dto.DraftFamilyMember;
import com.questionnaire.questionnaire_platform.dto.DraftStructuredAnswer;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberCreateRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberResponse;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmationResult;
import com.questionnaire.questionnaire_platform.dto.QuestionResponseView;
import com.questionnaire.questionnaire_platform.dto.TemplateAnswersConfirmRequest;
import com.questionnaire.questionnaire_platform.entity.Question;
import com.questionnaire.questionnaire_platform.exception.ResourceNotFoundException;
import com.questionnaire.questionnaire_platform.repository.QuestionRepository;
import com.questionnaire.questionnaire_platform.repository.QuestionnaireSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Phase 2 Ticket 6: persists a patient-confirmed narrative draft (whole-family, Ticket 4/7) through
// the exact same services a manual, click-through patient already writes through - no separate AI
// database, nothing new in the write path itself. See
// docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md §7.2.
//
// Deliberately NOT @Transactional: FamilyMemberService.create() and
// AssessmentService.submitConfirmedAnswer() are each already their own independent @Transactional
// method. That's what lets one item's failure leave every earlier item's success in place -
// wrapping this service in an outer transaction would roll every success back the moment any later
// item throws, defeating the partial-progress tolerance this design requires.
//
// Explicit relationship linking, scoped to what the draft can actually express: FamilyMemberService
// .create() already records the drafted relationshipType as a FAMILY_MEMBER_ROLE unconditionally,
// and auto-creates the PARENT_CHILD/PARTNER_RELATIONSHIP graph edge for the types it owns (parent,
// child, spouse - see its own autoCreateGraphEdges). For every other relationshipType (siblings,
// grandparents, aunts/uncles, cousins, nieces/nephews) the existing guided UI requires a SEPARATE,
// explicit relationships/parent-child or relationships/partners call naming a THIRD party (e.g. "my
// sister's mother is also my mother") - but DraftFamilyMember carries only one scope+relationshipType
// per drafted person, never a second anchor for that kind of edge, so there is nothing here for this
// orchestrator to call that FamilyMemberService.create() hasn't already recorded via the role itself.
@Service
@RequiredArgsConstructor
public class NarrativeConfirmationService {

    private final QuestionnaireSessionRepository sessionRepository;
    private final QuestionRepository questionRepository;
    private final AssessmentService assessmentService;
    private final FamilyMemberService familyMemberService;
    private final FamilyNarrativeExtractionService extractionService;
    private final ObjectMapper objectMapper;

    public NarrativeConfirmationResult confirm(UUID sessionId, NarrativeConfirmRequest request) {
        if (!sessionRepository.existsById(sessionId)) {
            throw new ResourceNotFoundException("Session " + sessionId + " not found");
        }

        List<ConfirmationItemOutcome> outcomes = new ArrayList<>();
        for (DraftStructuredAnswer answer : request.probandAnswers()) {
            outcomes.add(submitAnswerOutcome("answer:" + answer.answerKey(), sessionId, null, answer));
        }
        confirmFamilyMembers(sessionId, request.familyMembers(), outcomes);

        return new NarrativeConfirmationResult(outcomes);
    }

    // Phase 2 Ticket 8: the per-template narrative box's confirm step - reuses the exact same
    // per-answer path (submitAnswerOutcome -> AssessmentService.submitConfirmedAnswer) the
    // whole-family narrative's probandAnswers use above, just for an arbitrary existing subject
    // instead of always the proband. TemplateAnswersConfirmRequest has no field for a family member
    // or relationship, so there is nothing here that could create either - "answers-only" by
    // construction, not by convention.
    public NarrativeConfirmationResult confirmAnswersOnly(UUID sessionId, TemplateAnswersConfirmRequest request) {
        if (!sessionRepository.existsById(sessionId)) {
            throw new ResourceNotFoundException("Session " + sessionId + " not found");
        }

        List<ConfirmationItemOutcome> outcomes = new ArrayList<>();
        for (DraftStructuredAnswer answer : request.answers()) {
            outcomes.add(submitAnswerOutcome("answer:" + answer.answerKey(), sessionId, request.familyMemberId(), answer));
        }
        return new NarrativeConfirmationResult(outcomes);
    }

    // --- family members, in dependency order ------------------------------------------------

    // A drafted family member whose scopeItemRef names another drafted family member can't be
    // created until that other item's own real UUID is known - repeatedly sweeps the pending list,
    // creating whatever is currently resolvable, until a full pass makes no progress. Whatever is
    // left at that point names a scopeItemRef this request never resolves (an invalid reference, or
    // a dependency chain broken by an earlier failure already recorded below) and is reported failed.
    private void confirmFamilyMembers(UUID sessionId, List<DraftFamilyMember> drafts, List<ConfirmationItemOutcome> outcomes) {
        Map<String, UUID> resolved = new LinkedHashMap<>();
        Set<String> failed = new LinkedHashSet<>();
        List<DraftFamilyMember> pending = new ArrayList<>(drafts);

        boolean progress = true;
        while (!pending.isEmpty() && progress) {
            progress = false;
            Iterator<DraftFamilyMember> iterator = pending.iterator();
            while (iterator.hasNext()) {
                DraftFamilyMember draft = iterator.next();
                ScopeResolution scope = resolveScope(draft.scopeItemRef(), resolved, failed);
                if (scope.pending()) {
                    continue;
                }
                iterator.remove();
                progress = true;

                if (scope.failed()) {
                    failed.add(draft.itemRef());
                    outcomes.add(failedOutcome(draft.itemRef(),
                            "Depends on family member '" + draft.scopeItemRef() + "', which failed"));
                    continue;
                }

                confirmOneFamilyMember(sessionId, draft, scope.scopeId(), resolved, failed, outcomes);
            }
        }

        for (DraftFamilyMember draft : pending) {
            failed.add(draft.itemRef());
            outcomes.add(failedOutcome(draft.itemRef(),
                    "scopeItemRef '" + draft.scopeItemRef() + "' does not refer to the proband, an existing "
                            + "family member, or another family member in this same request"));
        }
    }

    private void confirmOneFamilyMember(UUID sessionId, DraftFamilyMember draft, UUID scopeId,
                                         Map<String, UUID> resolved, Set<String> failed,
                                         List<ConfirmationItemOutcome> outcomes) {
        FamilyMemberResponse created;
        try {
            created = familyMemberService.create(sessionId,
                    new FamilyMemberCreateRequest(draft.relationshipType(), draft.maternalPaternalSide(), scopeId));
        } catch (RuntimeException e) {
            failed.add(draft.itemRef());
            outcomes.add(failedOutcome(draft.itemRef(), e.getMessage()));
            return;
        }

        resolved.put(draft.itemRef(), created.id());
        outcomes.add(new ConfirmationItemOutcome(draft.itemRef(), ConfirmationStatus.SUCCESS, created.id(), null));

        applyVitalStatus(sessionId, created.id(), draft, outcomes);
        for (DraftStructuredAnswer answer : draft.structuredAnswers()) {
            outcomes.add(submitAnswerOutcome(draft.itemRef() + ":" + answer.answerKey(), sessionId, created.id(), answer));
        }
    }

    // deceased/deceasedDateTime/causeOfDeath are fixed DraftFamilyMember fields (not generic
    // structuredAnswers) only because FamilyNarrativeExtractionService's own response schema models
    // them that way (Ticket 4) - they replay through the exact same answer_key-driven path
    // (PersonAnswerWriter/FamilyMemberAnswerWriter's "deceased"/"deceased_date_time"/"cause_of_death"
    // cases) as every other structured answer.
    private void applyVitalStatus(UUID sessionId, UUID familyMemberId, DraftFamilyMember draft,
                                   List<ConfirmationItemOutcome> outcomes) {
        if (draft.deceased() != null) {
            outcomes.add(submitAnswerOutcome(draft.itemRef() + ":deceased", sessionId, familyMemberId,
                    new DraftStructuredAnswer("deceased", objectMapper.valueToTree(draft.deceased()))));
        }
        if (draft.deceasedDateTime() != null) {
            outcomes.add(submitAnswerOutcome(draft.itemRef() + ":deceased_date_time", sessionId, familyMemberId,
                    new DraftStructuredAnswer("deceased_date_time", objectMapper.valueToTree(draft.deceasedDateTime()))));
        }
        if (draft.causeOfDeath() != null) {
            outcomes.add(submitAnswerOutcome(draft.itemRef() + ":cause_of_death", sessionId, familyMemberId,
                    new DraftStructuredAnswer("cause_of_death", objectMapper.valueToTree(draft.causeOfDeath()))));
        }
    }

    private ConfirmationItemOutcome submitAnswerOutcome(String itemRef, UUID sessionId, UUID familyMemberId,
                                                          DraftStructuredAnswer answer) {
        Question question = questionRepository.findByAnswerKey(answer.answerKey()).orElse(null);
        if (question == null) {
            return failedOutcome(itemRef, "No question exists with answerKey '" + answer.answerKey() + "'");
        }
        try {
            // Re-coerces here, not only at the narrative's original extraction - a retry replays
            // whatever value the patient's browser still holds (the model's original string, or one
            // the patient edited by hand), and a value that didn't fit its question's real type the
            // first time would otherwise fail identically on every retry forever, even once
            // coerceValueIfString itself is improved to handle it.
            JsonNode value = extractionService.coerceValueIfString(answer.answerKey(), answer.value());
            QuestionResponseView response = assessmentService.submitConfirmedAnswer(
                    sessionId, familyMemberId, question.getId(), value);
            return new ConfirmationItemOutcome(itemRef, ConfirmationStatus.SUCCESS, response.id(), null);
        } catch (RuntimeException e) {
            return failedOutcome(itemRef, e.getMessage());
        }
    }

    private ConfirmationItemOutcome failedOutcome(String itemRef, String reason) {
        return new ConfirmationItemOutcome(itemRef, ConfirmationStatus.FAILED, null, reason);
    }

    // pending: scopeItemRef names another drafted item that hasn't been attempted yet - try again
    // next pass. failed: that item was already attempted and failed. Neither: scopeId is resolved
    // (null means "the proband", the request's own default scope).
    private record ScopeResolution(boolean pending, boolean failed, UUID scopeId) {
    }

    // A non-null scopeItemRef is either (a) a real, already-persisted UUID - the proband, or a
    // family member from an earlier confirm call (this is what makes retrying a dependent item
    // possible after its own scope already succeeded, without resending the whole draft) - or (b)
    // another drafted item's own itemRef within this same request.
    private ScopeResolution resolveScope(String scopeItemRef, Map<String, UUID> resolved, Set<String> failed) {
        if (scopeItemRef == null) {
            return new ScopeResolution(false, false, null);
        }
        UUID asUuid = tryParseUuid(scopeItemRef);
        if (asUuid != null) {
            return new ScopeResolution(false, false, asUuid);
        }
        if (resolved.containsKey(scopeItemRef)) {
            return new ScopeResolution(false, false, resolved.get(scopeItemRef));
        }
        if (failed.contains(scopeItemRef)) {
            return new ScopeResolution(false, true, null);
        }
        return new ScopeResolution(true, false, null);
    }

    private static UUID tryParseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
