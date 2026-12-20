package com.questionnaire.questionnaire_platform.dto;

import java.util.List;

// degraded/degradedReason are never asked of the model - FamilyNarrativeExtractionService sets
// them itself whenever the local model couldn't be reached, returned something other than 200, or
// its output didn't parse into the expected shape. A degraded draft still comes back as HTTP 200
// (empty-ish, not an error page) so the patient can fall back to the ordinary guided questionnaire.
public record NarrativeExtractionDraft(
        List<DraftStructuredAnswer> probandAnswers,
        List<DraftFamilyMember> familyMembers,
        List<String> unmatchedFragments,
        boolean degraded,
        String degradedReason) {
}
