package com.questionnaire.questionnaire_platform.dto;

import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import com.questionnaire.questionnaire_platform.entity.RelationshipType;

import java.util.List;

// itemRef is assigned by FamilyNarrativeExtractionService itself (a sequential "fm-1", "fm-2", ...
// per draft) so a later confirmation step and the frontend can reference a drafted-but-not-yet-
// persisted person by a stable key. scopeItemRef is a draft-local reference to another
// DraftFamilyMember's own itemRef within the same draft (never a persisted UUID) - null means
// this member is described relative to the proband. Whether relationshipType is one the
// confirmation step auto-links (via FamilyMemberService's own create-time graph-edge logic) or
// one that needs an explicit relationship call is not represented here; that's purely a
// behavioral rule the confirmation service applies based on relationshipType's value.
public record DraftFamilyMember(
        String itemRef,
        String label,
        RelationshipType relationshipType,
        MaternalPaternalSideType maternalPaternalSide,
        String scopeItemRef,
        Boolean deceased,
        String deceasedDateTime,
        String causeOfDeath,
        List<DraftStructuredAnswer> structuredAnswers) {
}
