package com.questionnaire.questionnaire_platform.dto;

import com.questionnaire.questionnaire_platform.entity.MatingLineType;
import com.questionnaire.questionnaire_platform.entity.RelationshipStatusType;
import com.questionnaire.questionnaire_platform.entity.ReproductiveStatusType;

// Narrow correction endpoint (CRUD gap), same philosophy as FamilyMemberUpdateRequest: personAId/
// personBId are NOT editable here - who the two partners are is the relationship's identity, and
// changing it would leave any already-auto-created edges (autoLinkOppositeParentAsPartner,
// backfillSecondParentForExistingChildren) pointing at the wrong people. Getting the mating-line/
// reproductive/consanguinity details wrong is a simple, unambiguous mistake to let a user fix
// in place instead of forcing a delete+recreate.
public record PartnerRelationshipUpdateRequest(
        MatingLineType matingLineType,
        ReproductiveStatusType reproductiveStatus,
        Integer unshownChildrenCount,
        RelationshipStatusType relationshipStatus,
        Boolean consanguineous,
        String consanguinityDegree,
        Integer endedYear
) {
}
