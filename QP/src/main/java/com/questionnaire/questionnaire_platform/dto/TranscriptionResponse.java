package com.questionnaire.questionnaire_platform.dto;

// degraded/degradedReason are never asked of whisper.cpp - SpeechToTextService sets them itself
// whenever the local transcription model couldn't be reached, returned something other than 200,
// or its output didn't parse into the expected shape. A degraded response still comes back as
// HTTP 200 (empty transcript, not an error page) so the patient can fall back to typed input.
public record TranscriptionResponse(String transcript, boolean degraded, String degradedReason) {
}
