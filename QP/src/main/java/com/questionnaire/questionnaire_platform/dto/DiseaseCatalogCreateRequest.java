package com.questionnaire.questionnaire_platform.dto;

import jakarta.validation.constraints.NotBlank;

public record DiseaseCatalogCreateRequest(
        @NotBlank(message = "name is required")
        String name,

        String abbreviation,

        String defaultColor,

        // Lower number = higher priority. Null = unprioritized, sorts last when a pedigree
        // references more than 4 distinct diseases (PedigreeExportService.buildDiseaseCatalog).
        Integer priority
) {
}
