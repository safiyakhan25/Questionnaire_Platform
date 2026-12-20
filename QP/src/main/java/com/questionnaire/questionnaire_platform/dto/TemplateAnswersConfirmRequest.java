package com.questionnaire.questionnaire_platform.dto;

import java.util.List;
import java.util.UUID;

// Phase 2 Ticket 8: confirms a template-scoped narrative draft (TemplateNarrativeExtractionDraft)
// for exactly one existing subject - null familyMemberId means the proband, set means that family
// member, same convention as AnswerSubmitRequest's own. There is deliberately no field through
// which this request could create a family member or relationship - "answers-only" is enforced by
// this DTO's own shape, not by caller discipline.
public record TemplateAnswersConfirmRequest(UUID familyMemberId, List<DraftStructuredAnswer> answers) {
    public TemplateAnswersConfirmRequest {
        answers = answers == null ? List.of() : answers;
    }
}
