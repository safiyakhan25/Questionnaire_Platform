package com.questionnaire.questionnaire_platform.dto;

import com.questionnaire.questionnaire_platform.entity.DiseaseCatalog;

import java.time.LocalDateTime;
import java.util.UUID;

public record DiseaseCatalogResponse(
        UUID id,
        String name,
        String abbreviation,
        String defaultColor,
        Integer priority,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static DiseaseCatalogResponse from(DiseaseCatalog catalog) {
        return new DiseaseCatalogResponse(
                catalog.getId(),
                catalog.getName(),
                catalog.getAbbreviation(),
                catalog.getDefaultColor(),
                catalog.getPriority(),
                catalog.getCreatedAt(),
                catalog.getUpdatedAt()
        );
    }
}
