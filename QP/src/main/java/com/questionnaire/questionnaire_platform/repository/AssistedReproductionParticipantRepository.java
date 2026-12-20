package com.questionnaire.questionnaire_platform.repository;

import com.questionnaire.questionnaire_platform.entity.AssistedReproductionParticipant;
import com.questionnaire.questionnaire_platform.entity.AssistedReproductionParticipantRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AssistedReproductionParticipantRepository extends JpaRepository<AssistedReproductionParticipant, UUID> {

    List<AssistedReproductionParticipant> findAllByAssistedReproductionId(UUID assistedReproductionId);

    void deleteAllByAssistedReproductionId(UUID assistedReproductionId);

    // Export-logic gap: the pedigree export used to hardcode donor=false for every individual, even
    // though a person can be recorded here as an EGG_DONOR/SPERM_DONOR for someone ELSE's
    // assisted-reproduction record (this looks up "is this individual a donor anywhere", not
    // "what record resulted in this individual" - that's populatePedigreeExtensions's own,
    // unrelated findByIndividualPersonId/findByIndividualFamilyMemberId lookup).
    boolean existsByParticipantPersonIdAndParticipantRoleIn(UUID participantPersonId, Collection<AssistedReproductionParticipantRole> roles);

    boolean existsByParticipantFamilyMemberIdAndParticipantRoleIn(UUID participantFamilyMemberId, Collection<AssistedReproductionParticipantRole> roles);
}
