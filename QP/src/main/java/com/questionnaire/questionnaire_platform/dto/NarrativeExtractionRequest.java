package com.questionnaire.questionnaire_platform.dto;

import jakarta.validation.constraints.NotBlank;

public record NarrativeExtractionRequest(@NotBlank String narrative) {
}
