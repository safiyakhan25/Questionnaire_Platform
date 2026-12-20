package com.questionnaire.questionnaire_platform.dto;

import jakarta.validation.constraints.NotBlank;

public record DiseaseCatalogUpdateRequest(
        @NotBlank(message = "name is required")
        String name,

        String abbreviation,

        String defaultColor,

        Integer priority
) {
}
