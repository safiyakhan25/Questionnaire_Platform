package com.questionnaire.questionnaire_platform.dto;

import java.time.LocalDateTime;
import java.util.UUID;

// completionPercentage is null (not 0) when this template has no mandatory, currently-visible
// questions for this subject - same "nothing to divide by" convention SubjectRemainingItems
// already uses, so the sidebar can show "No required questions" instead of a misleading 0%/100%.
public record VisitedTemplateResponse(
        UUID templateId,
        String templateCode,
        String templateName,
        LocalDateTime firstAnsweredAt,
        Integer completionPercentage
) {
}
