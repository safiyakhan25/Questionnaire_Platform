package com.questionnaire.questionnaire_platform.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

// Unlike PartnerRelationshipUpdateRequest, parentId/childFamilyMemberId ARE editable here - they
// are the only two fields this relationship has, so "fix a wrong edge" necessarily means repointing
// one or both of them (the alternative being delete+recreate, which this endpoint exists to avoid).
public record ParentChildRelationshipUpdateRequest(
        @NotNull(message = "parentId is required")
        UUID parentId,

        @NotNull(message = "childFamilyMemberId is required")
        UUID childFamilyMemberId
) {
}
