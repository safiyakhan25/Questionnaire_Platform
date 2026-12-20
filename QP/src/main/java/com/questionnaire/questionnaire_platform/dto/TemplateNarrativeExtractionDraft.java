package com.questionnaire.questionnaire_platform.dto;

import java.util.List;

// Phase 2 Ticket 8: the per-template narrative box's draft - narrower than
// NarrativeExtractionDraft, since the subject and the candidate fields (the current template's own
// live questions) are both already known from context. No familyMembers - a template-scoped draft
// can never create a family member or relationship. outOfScopeFragments holds anything that
// referred to a different person or didn't match one of this template's own fields - never
// silently assigned to the current subject. degraded/degradedReason follow the same convention as
// NarrativeExtractionDraft's own.
public record TemplateNarrativeExtractionDraft(
        List<DraftStructuredAnswer> answers,
        List<String> outOfScopeFragments,
        boolean degraded,
        String degradedReason) {
}
