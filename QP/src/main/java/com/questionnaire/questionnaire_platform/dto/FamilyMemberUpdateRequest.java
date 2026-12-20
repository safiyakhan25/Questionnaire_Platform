package com.questionnaire.questionnaire_platform.dto;

import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import jakarta.validation.constraints.NotNull;

// Corrects a family member's side after the fact (e.g. added as MATERNAL by mistake). Deliberately
// narrow: relationshipType lives in FAMILY_MEMBER_ROLE, keyed by scope, and a family member can
// hold more than one role - renaming "the" relationship isn't a single well-defined field edit the
// way maternalPaternalSide is, so that stays out of scope for this endpoint.
public record FamilyMemberUpdateRequest(
        @NotNull(message = "maternalPaternalSide is required")
        MaternalPaternalSideType maternalPaternalSide
) {
}
