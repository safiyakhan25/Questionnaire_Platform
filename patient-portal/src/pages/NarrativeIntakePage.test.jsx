import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { vi } from 'vitest';
import NarrativeIntakePage from './NarrativeIntakePage';
import * as client from '../api/client';

const EMPTY_DRAFT = { probandAnswers: [], familyMembers: [], unmatchedFragments: [], degraded: false, degradedReason: null };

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

function renderPage(props = {}) {
  const onClose = vi.fn();
  const onConfirmed = vi.fn();
  const utils = render(<NarrativeIntakePage sessionId="s1" onClose={onClose} onConfirmed={onConfirmed} {...props} />);
  return { onClose, onConfirmed, ...utils };
}

it('disables Extract information until the patient has typed something', () => {
  renderPage();
  expect(screen.getByRole('button', { name: /extract information/i })).toBeDisabled();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  expect(screen.getByRole('button', { name: /extract information/i })).not.toBeDisabled();
});

it('disables Extract information while a voice recording is in progress', async () => {
  vi.spyOn(client, 'narrativeExtraction');
  renderPage();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Something typed first.' } });
  expect(screen.getByRole('button', { name: /extract information/i })).not.toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: /^record$/i }));
  expect(await screen.findByRole('button', { name: /stop/i })).toBeInTheDocument();

  expect(screen.getByRole('button', { name: /extract information/i })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));
  expect(client.narrativeExtraction).not.toHaveBeenCalled();
});

it('extracts the narrative and moves to the review step on a non-degraded draft', async () => {
  vi.spyOn(client, 'narrativeExtraction').mockResolvedValue(EMPTY_DRAFT);
  renderPage();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  expect(await screen.findByText(/review before saving/i)).toBeInTheDocument();
  expect(client.narrativeExtraction).toHaveBeenCalledWith('s1', 'My mother is alive.');
});

it('shows the degraded reason and stays on the intake step when the model degrades', async () => {
  vi.spyOn(client, 'narrativeExtraction').mockResolvedValue({
    ...EMPTY_DRAFT, degraded: true, degradedReason: 'The local extraction model is not reachable.',
  });
  renderPage();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  expect(await screen.findByText('The local extraction model is not reachable.')).toBeInTheDocument();
  expect(screen.queryByText(/review before saving/i)).not.toBeInTheDocument();
});

it('shows a fallback message when the extraction request itself fails', async () => {
  vi.spyOn(client, 'narrativeExtraction').mockRejectedValue(new client.ApiError(503, 'unreachable'));
  renderPage();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  await waitFor(() => expect(screen.getByText('unreachable')).toBeInTheDocument());
});

it('calls onClose without ever calling narrativeExtraction when the patient cancels', () => {
  vi.spyOn(client, 'narrativeExtraction');
  const { onClose } = renderPage();

  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

  expect(onClose).toHaveBeenCalled();
  expect(client.narrativeExtraction).not.toHaveBeenCalled();
});

it('renders the review step inline, with no dialog role of its own (the caller is responsible for any popup wrapper)', async () => {
  vi.spyOn(client, 'narrativeExtraction').mockResolvedValue(EMPTY_DRAFT);
  renderPage();

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  fireEvent.click(screen.getByRole('button', { name: /extract information/i }));

  expect(await screen.findByText(/review before saving/i)).toBeInTheDocument();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});
