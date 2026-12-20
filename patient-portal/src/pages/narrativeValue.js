// Shared by NarrativeReviewPage (Ticket 7) and TemplateNarrativeBox (Ticket 8) - a structured-
// answer value is typed (string/number/boolean/array) once it reaches the frontend (extraction
// coerces it server-side, see FamilyNarrativeExtractionService.coerceValue), displayed as plain
// text for a string and as JSON for anything else, and parsed back the same way on edit so it
// round-trips as the same type rather than silently turning into a string the question's own
// validator would reject.
export function displayValue(value) {
  return typeof value === 'string' ? value : JSON.stringify(value);
}

export function parseEditedValue(raw) {
  try {
    return JSON.parse(raw);
  } catch {
    return raw;
  }
}

export function answerLabel(answerKey) {
  return answerKey.replaceAll('_', ' ');
}
