package com.questionnaire.questionnaire_platform.dto;

import java.util.List;

// What the frontend sends to POST /{sessionId}/narrative-confirm: the (possibly patient-edited)
// draft from narrative extraction (Ticket 4/7). A retry resends this same shape containing only
// the subset of items that previously failed (see NarrativeConfirmationService) - nothing more is
// needed, since a failed item was never persisted. A family member's scopeItemRef may name either
// another family member in this same request or, on a retry, a family member (or the proband) that
// already exists from an earlier confirm call - see NarrativeConfirmationService.resolveScope.
public record NarrativeConfirmRequest(List<DraftStructuredAnswer> probandAnswers, List<DraftFamilyMember> familyMembers) {
    public NarrativeConfirmRequest {
        probandAnswers = probandAnswers == null ? List.of() : probandAnswers;
        familyMembers = familyMembers == null ? List.of() : familyMembers;
    }
}
