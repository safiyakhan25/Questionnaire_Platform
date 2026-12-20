package com.questionnaire.questionnaire_platform.dto;

import java.util.List;
import java.util.UUID;

// completionPercentage is null (not 0) when totalMandatoryCount == 0 - the frontend shows
// "No required questions" in that case, never a division-by-zero or a misleading 0%/100%.
// `remaining` holds every currently-visible, unanswered question for this subject - mandatory and
// optional alike (each entry's own `required` flag tells them apart) - so the frontend can both
// mark optional items and jump straight to any one of them.
public record SubjectRemainingItems(
        UUID familyMemberId,
        String subjectLabel,
        List<RemainingQuestionView> remaining,
        int answeredMandatoryCount,
        int totalMandatoryCount,
        Integer completionPercentage
) {
}
