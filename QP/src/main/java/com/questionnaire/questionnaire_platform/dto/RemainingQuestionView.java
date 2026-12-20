package com.questionnaire.questionnaire_platform.dto;

import java.util.UUID;

// One currently-visible, unanswered question for a subject - mandatory (required=true) or
// optional (required=false). templateId/templateCode/templateName are carried on every entry
// (not just once per template) so the frontend can jump straight to the owning template for any
// single item without a second lookup.
public record RemainingQuestionView(
        UUID templateId,
        String templateCode,
        String templateName,
        UUID questionId,
        String answerKey,
        String questionText,
        boolean required
) {
}
