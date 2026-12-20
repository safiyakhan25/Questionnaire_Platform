package com.questionnaire.questionnaire_platform.dto;

import java.util.UUID;

// One drafted item's outcome, keyed by the same itemRef the frontend assigned when building the
// draft - a family member's own itemRef, or (synthesized by NarrativeConfirmationService) "answer:"
// + answerKey for a proband-level answer, or "<familyMemberItemRef>:" + answerKey for one of a
// drafted family member's own structured answers/vital-status fields. createdId is the new family
// member's id or the new QUESTION_RESPONSE's id on SUCCESS, null on FAILED; reason is null on
// SUCCESS, a human-readable explanation (the triggering exception's own message) on FAILED.
public record ConfirmationItemOutcome(String itemRef, ConfirmationStatus status, UUID createdId, String reason) {
}
