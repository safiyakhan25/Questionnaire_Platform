package com.questionnaire.questionnaire_platform.dto;

import tools.jackson.databind.JsonNode;

// Same answerKey/value shape the /answer endpoint already accepts (AnswerSubmitRequest) - a
// confirmed draft answer is replayed through the ordinary submitAnswer path unchanged.
public record DraftStructuredAnswer(String answerKey, JsonNode value) {
}
