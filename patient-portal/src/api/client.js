const BASE_URL = import.meta.env.VITE_API_BASE_URL ?? 'http://localhost:8081/api/v1';

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function request(path, { method = 'GET', body } = {}) {
  const headers = { 'Content-Type': 'application/json', Accept: 'application/json' };

  const res = await fetch(`${BASE_URL}${path}`, {
    method,
    headers,
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  });

  // A DELETE returns 204 No Content with an empty body - res.json() throws a SyntaxError on
  // empty input rather than the ApiError callers actually handle, so it needs its own branch.
  if (res.status === 204) {
    if (!res.ok) throw new ApiError(res.status, 'Request failed');
    return null;
  }

  const data = await res.json();
  if (!res.ok) {
    throw new ApiError(res.status, data?.message ?? 'Request failed');
  }
  return data;
}

export const getSessions = () => request('/assessment/sessions');

export const startAssessment = ({ sessionId } = {}) =>
  request('/assessment/start', { method: 'POST', body: { sessionId: sessionId ?? null } });

export const deleteSession = (sessionId) =>
  request(`/assessment/${sessionId}`, { method: 'DELETE' });

const fmQuery = (familyMemberId) => (familyMemberId ? `?familyMemberId=${familyMemberId}` : '');

export const getCurrentTemplate = (sessionId, familyMemberId) =>
  request(`/assessment/${sessionId}/current-template${fmQuery(familyMemberId)}`);

export const nextTemplate = (sessionId, familyMemberId) =>
  request(`/assessment/${sessionId}/next-template${fmQuery(familyMemberId)}`, { method: 'POST' });

export const submitAnswer = (sessionId, { questionId, value, familyMemberId }) =>
  request(`/assessment/${sessionId}/answer`, {
    method: 'POST',
    body: { questionId, value, familyMemberId },
  });

export const getVisitedTemplates = (sessionId, familyMemberId) =>
  request(`/assessment/${sessionId}/visited-templates${fmQuery(familyMemberId)}`);

export const viewVisitedTemplate = (sessionId, templateId, familyMemberId) =>
  request(`/assessment/${sessionId}/templates/${templateId}${fmQuery(familyMemberId)}`);

export const resumeAtTemplate = (sessionId, templateId, familyMemberId) =>
  request(`/assessment/${sessionId}/templates/${templateId}/resume-here${fmQuery(familyMemberId)}`, { method: 'POST' });

export const addFamilyMember = (sessionId, { relationshipType, maternalPaternalSide, scopeId }) =>
  request(`/assessment/${sessionId}/family-members`, {
    method: 'POST',
    body: { relationshipType, maternalPaternalSide, scopeId },
  });

export const getFamilyMembers = (sessionId) =>
  request(`/assessment/${sessionId}/family-members`);

export const updateFamilyMember = (sessionId, familyMemberId, { maternalPaternalSide }) =>
  request(`/assessment/${sessionId}/family-members/${familyMemberId}`, {
    method: 'PATCH',
    body: { maternalPaternalSide },
  });

export const deleteFamilyMember = (sessionId, familyMemberId) =>
  request(`/assessment/${sessionId}/family-members/${familyMemberId}`, { method: 'DELETE' });

export const getFamilyMember = (sessionId, familyMemberId) =>
  request(`/assessment/${sessionId}/family-members/${familyMemberId}`);

export const getRelativeCountReconciliation = (sessionId) =>
  request(`/assessment/${sessionId}/family-members/reconciliation`);

export const createPartnerRelationship = (sessionId, body) =>
  request(`/assessment/${sessionId}/relationships/partners`, { method: 'POST', body });

export const getPartnerRelationships = (sessionId) =>
  request(`/assessment/${sessionId}/relationships/partners`);

export const updatePartnerRelationship = (sessionId, relationshipId, body) =>
  request(`/assessment/${sessionId}/relationships/partners/${relationshipId}`, { method: 'PATCH', body });

export const deletePartnerRelationship = (sessionId, relationshipId) =>
  request(`/assessment/${sessionId}/relationships/partners/${relationshipId}`, { method: 'DELETE' });

export const createParentChildRelationship = (sessionId, body) =>
  request(`/assessment/${sessionId}/relationships/parent-child`, { method: 'POST', body });

export const getParentChildRelationships = (sessionId) =>
  request(`/assessment/${sessionId}/relationships/parent-child`);

export const updateParentChildRelationship = (sessionId, relationshipId, body) =>
  request(`/assessment/${sessionId}/relationships/parent-child/${relationshipId}`, { method: 'PATCH', body });

export const deleteParentChildRelationship = (sessionId, relationshipId) =>
  request(`/assessment/${sessionId}/relationships/parent-child/${relationshipId}`, { method: 'DELETE' });

export const getPedigreeExport = (sessionId) =>
  request(`/assessment/${sessionId}/pedigree-export`);

// Phase 2 Ticket 4: a draft only - nothing is persisted until narrativeConfirm is called below.
// Always 200 even when the local model degraded; result.degraded/degradedReason say whether the
// draft is usable (see FamilyNarrativeExtractionService).
export const narrativeExtraction = (sessionId, narrative) =>
  request(`/assessment/${sessionId}/narrative-extraction`, { method: 'POST', body: { narrative } });

// Phase 2 Ticket 6: persists a (possibly patient-edited) draft. Always 200 - a partial failure
// (e.g. a duplicate relationship) is reported per item in result.outcomes, never an HTTP error. A
// retry is the same call with a smaller { probandAnswers, familyMembers } containing only the
// previously failed items.
export const narrativeConfirm = (sessionId, { probandAnswers, familyMembers }) =>
  request(`/assessment/${sessionId}/narrative-confirm`, {
    method: 'POST',
    body: { probandAnswers, familyMembers },
  });

// Phase 2 Ticket 8: the per-template "anything else about this person?" box - a draft scoped to
// templateId's own live questions and the given subject only. Same always-200/degraded contract.
export const templateNarrativeExtraction = (sessionId, templateId, familyMemberId, narrative) =>
  request(`/assessment/${sessionId}/templates/${templateId}/narrative-extraction${fmQuery(familyMemberId)}`, {
    method: 'POST',
    body: { narrative },
  });

// Phase 2 Ticket 8: confirms a template-scoped draft - answers only, for one existing subject;
// there is no field here for a family member or relationship (see
// NarrativeConfirmationService.confirmAnswersOnly).
export const narrativeConfirmAnswers = (sessionId, { familyMemberId, answers }) =>
  request(`/assessment/${sessionId}/narrative-confirm-answers`, {
    method: 'POST',
    body: { familyMemberId, answers },
  });

// Not routed through request() - that helper always calls res.json(), which fails on the binary
// image bytes a successful render returns. Only the error path is JSON here.
export const getPedigreeDiagram = async (sessionId, format = 'svg') => {
  const res = await fetch(`${BASE_URL}/assessment/${sessionId}/pedigree-diagram?format=${format}`);
  if (!res.ok) {
    const data = await res.json().catch(() => null);
    throw new ApiError(res.status, data?.message ?? 'Request failed');
  }
  return res.blob();
};

// Not routed through request() either - the body here is the raw recorded audio Blob, not JSON,
// so it needs its own Content-Type (the blob's own mime type) instead of request()'s fixed
// application/json. The backend always answers 200 with a {transcript, degraded, degradedReason}
// body, even when the local model degraded, so there is no separate error path to handle here.
export const transcribeAudio = async (sessionId, audioBlob) => {
  const res = await fetch(`${BASE_URL}/assessment/${sessionId}/transcribe`, {
    method: 'POST',
    headers: { 'Content-Type': audioBlob.type || 'application/octet-stream' },
    body: audioBlob,
  });
  const data = await res.json();
  if (!res.ok) {
    throw new ApiError(res.status, data?.message ?? 'Request failed');
  }
  return data;
};
