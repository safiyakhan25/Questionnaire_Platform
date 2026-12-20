import { describe, it, expect, vi, beforeEach } from 'vitest';
import {
  getSessions, startAssessment, resumeAtTemplate, getPedigreeDiagram,
  getFamilyMember, getRelativeCountReconciliation, transcribeAudio, narrativeExtraction, narrativeConfirm,
  templateNarrativeExtraction, narrativeConfirmAnswers,
  createPartnerRelationship, getPartnerRelationships, updatePartnerRelationship, deletePartnerRelationship,
  createParentChildRelationship, getParentChildRelationships, updateParentChildRelationship, deleteParentChildRelationship,
} from './client';

describe('client', () => {
  beforeEach(() => { global.fetch = vi.fn(); });

  it('getSessions fetches the session list', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ([{ sessionId: 's1', displayName: 'Safiya' }]) });
    const result = await getSessions();
    expect(result).toEqual([{ sessionId: 's1', displayName: 'Safiya' }]);
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/sessions'),
      expect.objectContaining({ method: 'GET' })
    );
  });

  it('startAssessment posts the given sessionId to resume, or null to start fresh', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ sessionId: 's1' }) });
    await startAssessment({ sessionId: 's1' });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/start'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify({ sessionId: 's1' }) })
    );
  });

  it('throws ApiError carrying the backend message and status on a non-2xx response', async () => {
    global.fetch.mockResolvedValue({ ok: false, status: 404, json: async () => ({ message: 'not found' }) });
    await expect(getSessions()).rejects.toMatchObject({ status: 404, message: 'not found' });
  });

  it('sends an Accept: application/json header so an unmapped server error returns JSON, not an HTML error page', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ([]) });
    await getSessions();
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/sessions'),
      expect.objectContaining({ headers: expect.objectContaining({ Accept: 'application/json' }) })
    );
  });

  it('resumeAtTemplate posts to the backend\'s resume-here route', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ templateCode: 'DEMOGRAPHICS' }) });
    await resumeAtTemplate('s1', 't1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/templates/t1/resume-here'),
      expect.objectContaining({ method: 'POST' })
    );
  });

  it('getPedigreeDiagram resolves with the response blob on success, defaulting to svg', async () => {
    const blob = new Blob(['<svg/>'], { type: 'image/svg+xml' });
    global.fetch.mockResolvedValue({ ok: true, status: 200, blob: async () => blob });
    const result = await getPedigreeDiagram('s1');
    expect(result).toBe(blob);
    expect(global.fetch).toHaveBeenCalledWith(expect.stringContaining('/assessment/s1/pedigree-diagram?format=svg'));
  });

  it('getPedigreeDiagram requests the given format', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, blob: async () => new Blob([]) });
    await getPedigreeDiagram('s1', 'png');
    expect(global.fetch).toHaveBeenCalledWith(expect.stringContaining('/assessment/s1/pedigree-diagram?format=png'));
  });

  it('getPedigreeDiagram rejects with an ApiError built from the JSON error body on failure', async () => {
    global.fetch.mockResolvedValue({ ok: false, status: 503, json: async () => ({ message: 'Pedigree rendering service is not reachable' }) });
    await expect(getPedigreeDiagram('s1')).rejects.toMatchObject({ status: 503, message: 'Pedigree rendering service is not reachable' });
  });

  it('transcribeAudio posts the audio blob with its own content type and returns the parsed response', async () => {
    const blob = new Blob(['fake audio'], { type: 'audio/webm' });
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ transcript: 'My mother is alive.', degraded: false, degradedReason: null }) });

    const result = await transcribeAudio('s1', blob);

    expect(result).toEqual({ transcript: 'My mother is alive.', degraded: false, degradedReason: null });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/transcribe'),
      expect.objectContaining({ method: 'POST', body: blob, headers: { 'Content-Type': 'audio/webm' } })
    );
  });

  it('transcribeAudio rejects with an ApiError built from the JSON error body on failure', async () => {
    global.fetch.mockResolvedValue({ ok: false, status: 400, json: async () => ({ message: 'bad request' }) });
    await expect(transcribeAudio('s1', new Blob([]))).rejects.toMatchObject({ status: 400, message: 'bad request' });
  });

  it('narrativeExtraction posts the narrative text and returns the draft', async () => {
    const draft = { probandAnswers: [], familyMembers: [], unmatchedFragments: [], degraded: false, degradedReason: null };
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => draft });

    const result = await narrativeExtraction('s1', 'My mother is alive.');

    expect(result).toEqual(draft);
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/narrative-extraction'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify({ narrative: 'My mother is alive.' }) })
    );
  });

  it('narrativeConfirm posts the (possibly edited) draft and returns per-item outcomes', async () => {
    const result = { outcomes: [{ itemRef: 'fm-1', status: 'SUCCESS', createdId: 'id1', reason: null }] };
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => result });

    const body = { probandAnswers: [{ answerKey: 'first_name', value: 'Jane' }], familyMembers: [] };
    const returned = await narrativeConfirm('s1', body);

    expect(returned).toEqual(result);
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/narrative-confirm'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify(body) })
    );
  });

  it('templateNarrativeExtraction posts the narrative to the template-scoped route with familyMemberId as a query param', async () => {
    const draft = { answers: [], outOfScopeFragments: [], degraded: false, degradedReason: null };
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => draft });

    const result = await templateNarrativeExtraction('s1', 't1', 'fm1', 'Her name is Jane.');

    expect(result).toEqual(draft);
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/templates/t1/narrative-extraction?familyMemberId=fm1'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify({ narrative: 'Her name is Jane.' }) })
    );
  });

  it('narrativeConfirmAnswers posts the subject and answers and returns per-item outcomes', async () => {
    const result = { outcomes: [{ itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'r1', reason: null }] };
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => result });

    const body = { familyMemberId: 'fm1', answers: [{ answerKey: 'first_name', value: 'Jane' }] };
    const returned = await narrativeConfirmAnswers('s1', body);

    expect(returned).toEqual(result);
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/narrative-confirm-answers'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify(body) })
    );
  });

  it('getFamilyMember fetches a single family member by id', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ id: 'fm1' }) });
    await getFamilyMember('s1', 'fm1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/family-members/fm1'),
      expect.objectContaining({ method: 'GET' })
    );
  });

  it('getRelativeCountReconciliation fetches the reconciliation report', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ([]) });
    await getRelativeCountReconciliation('s1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/family-members/reconciliation'),
      expect.objectContaining({ method: 'GET' })
    );
  });

  it('createPartnerRelationship posts to the partners route', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ id: 'pr1' }) });
    await createPartnerRelationship('s1', { personAId: 'a', personBId: 'b' });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/partners'),
      expect.objectContaining({ method: 'POST', body: JSON.stringify({ personAId: 'a', personBId: 'b' }) })
    );
  });

  it('getPartnerRelationships fetches the partners list', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ([]) });
    await getPartnerRelationships('s1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/partners'),
      expect.objectContaining({ method: 'GET' })
    );
  });

  it('updatePartnerRelationship patches the given relationship', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ id: 'pr1' }) });
    await updatePartnerRelationship('s1', 'pr1', { consanguineous: true });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/partners/pr1'),
      expect.objectContaining({ method: 'PATCH', body: JSON.stringify({ consanguineous: true }) })
    );
  });

  it('deletePartnerRelationship deletes the given relationship', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 204 });
    await deletePartnerRelationship('s1', 'pr1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/partners/pr1'),
      expect.objectContaining({ method: 'DELETE' })
    );
  });

  it('createParentChildRelationship posts to the parent-child route', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ id: 'pc1' }) });
    await createParentChildRelationship('s1', { parentId: 'a', childFamilyMemberId: 'b' });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/parent-child'),
      expect.objectContaining({ method: 'POST' })
    );
  });

  it('getParentChildRelationships fetches the parent-child list', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ([]) });
    await getParentChildRelationships('s1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/parent-child'),
      expect.objectContaining({ method: 'GET' })
    );
  });

  it('updateParentChildRelationship patches the given relationship', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ id: 'pc1' }) });
    await updateParentChildRelationship('s1', 'pc1', { parentId: 'a', childFamilyMemberId: 'b' });
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/parent-child/pc1'),
      expect.objectContaining({ method: 'PATCH' })
    );
  });

  it('deleteParentChildRelationship deletes the given relationship', async () => {
    global.fetch.mockResolvedValue({ ok: true, status: 204 });
    await deleteParentChildRelationship('s1', 'pc1');
    expect(global.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/assessment/s1/relationships/parent-child/pc1'),
      expect.objectContaining({ method: 'DELETE' })
    );
  });
});
