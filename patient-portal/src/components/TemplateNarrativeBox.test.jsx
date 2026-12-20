import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { vi } from 'vitest';
import TemplateNarrativeBox from './TemplateNarrativeBox';
import * as client from '../api/client';

// Only needed by the recording-disables-Extract test below - every other test here never clicks
// Record, so the real VoiceNarrativeInput works against its plain textarea with no mocking.
class FakeMediaRecorder {
  constructor(stream) {
    this.stream = stream;
    this.mimeType = 'audio/webm';
  }
  start() {}
  stop() {
    this.ondataavailable?.({ data: new Blob(['fake audio'], { type: 'audio/webm' }) });
    this.onstop?.();
  }
}

beforeEach(() => {
  global.MediaRecorder = FakeMediaRecorder;
  global.navigator.mediaDevices = {
    getUserMedia: vi.fn().mockResolvedValue({ getTracks: () => [{ stop: vi.fn() }] }),
  };
});

function renderBox(props = {}) {
  const onAnswersConfirmed = vi.fn();
  const utils = render(
    <TemplateNarrativeBox sessionId="s1" templateId="t1" familyMemberId={null} onAnswersConfirmed={onAnswersConfirmed} {...props} />
  );
  return { onAnswersConfirmed, ...utils };
}

function open() {
  fireEvent.click(screen.getByRole('button', { name: /describe this section/i }));
}

it('stays collapsed until clicked, and never calls the extraction API before that', () => {
  vi.spyOn(client, 'templateNarrativeExtraction');
  renderBox();

  expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  expect(client.templateNarrativeExtraction).not.toHaveBeenCalled();
});

it('extracts answers scoped to this template/subject and shows out-of-scope fragments', async () => {
  vi.spyOn(client, 'templateNarrativeExtraction').mockResolvedValue({
    answers: [{ answerKey: 'first_name', value: 'Jane' }],
    outOfScopeFragments: ['her mother is also unwell'],
    degraded: false,
    degradedReason: null,
  });
  renderBox({ familyMemberId: 'fm1' });
  open();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: "Her name is Jane. Her mother is also unwell." } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  expect(await screen.findByLabelText(/first name/i)).toHaveValue('Jane');
  expect(screen.getByText('her mother is also unwell')).toBeInTheDocument();
  expect(client.templateNarrativeExtraction).toHaveBeenCalledWith('s1', 't1', 'fm1', "Her name is Jane. Her mother is also unwell.");
});

it('disables Extract information while a voice recording is in progress', async () => {
  vi.spyOn(client, 'templateNarrativeExtraction');
  renderBox();
  open();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Something typed first.' } });
  expect(screen.getByRole('button', { name: /extract information/i })).not.toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: /^record$/i }));
  expect(await screen.findByRole('button', { name: /stop/i })).toBeInTheDocument();

  expect(screen.getByRole('button', { name: /extract information/i })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));
  expect(client.templateNarrativeExtraction).not.toHaveBeenCalled();
});

it('shows the degraded reason and stays on the note step when the model degrades', async () => {
  vi.spyOn(client, 'templateNarrativeExtraction').mockResolvedValue({
    answers: [], outOfScopeFragments: [], degraded: true, degradedReason: 'The local extraction model is not reachable.',
  });
  renderBox();
  open();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Anything.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  expect(await screen.findByText('The local extraction model is not reachable.')).toBeInTheDocument();
  expect(screen.getByRole('textbox')).toBeInTheDocument();
});

it('confirms the extracted answers for the given subject, never sending a family member or relationship', async () => {
  vi.spyOn(client, 'templateNarrativeExtraction').mockResolvedValue({
    answers: [{ answerKey: 'first_name', value: 'Jane' }], outOfScopeFragments: [], degraded: false, degradedReason: null,
  });
  vi.spyOn(client, 'narrativeConfirmAnswers').mockResolvedValue({
    outcomes: [{ itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'r1', reason: null }],
  });
  const { onAnswersConfirmed } = renderBox({ familyMemberId: 'fm1' });
  open();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Her name is Jane.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));
  await screen.findByLabelText(/first name/i);

  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));

  await waitFor(() => expect(client.narrativeConfirmAnswers).toHaveBeenCalledWith('s1', {
    familyMemberId: 'fm1',
    answers: [{ answerKey: 'first_name', value: 'Jane' }],
  }));
  expect(await screen.findByText('Saved')).toBeInTheDocument();
  expect(onAnswersConfirmed).toHaveBeenCalled();
});

it('retrying resends only the answers that previously failed', async () => {
  vi.spyOn(client, 'templateNarrativeExtraction').mockResolvedValue({
    answers: [
      { answerKey: 'first_name', value: 'Jane' },
      { answerKey: 'last_name', value: 'Doe' },
    ],
    outOfScopeFragments: [], degraded: false, degradedReason: null,
  });
  vi.spyOn(client, 'narrativeConfirmAnswers').mockResolvedValueOnce({
    outcomes: [
      { itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'r1', reason: null },
      { itemRef: 'answer:last_name', status: 'FAILED', createdId: null, reason: 'boom' },
    ],
  });
  renderBox();
  open();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Her name is Jane Doe.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));
  await screen.findByLabelText(/first name/i);
  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));
  await screen.findByRole('button', { name: /retry failed items/i });

  client.narrativeConfirmAnswers.mockResolvedValueOnce({
    outcomes: [{ itemRef: 'answer:last_name', status: 'SUCCESS', createdId: 'r2', reason: null }],
  });
  fireEvent.click(screen.getByRole('button', { name: /retry failed items/i }));

  await waitFor(() => expect(client.narrativeConfirmAnswers).toHaveBeenNthCalledWith(2, 's1', {
    familyMemberId: null,
    answers: [{ answerKey: 'last_name', value: 'Doe' }],
  }));
});
