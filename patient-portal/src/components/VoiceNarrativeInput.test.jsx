import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { vi } from 'vitest';
import VoiceNarrativeInput from './VoiceNarrativeInput';
import * as client from '../api/client';

class FakeMediaRecorder {
  constructor(stream) {
    this.stream = stream;
    this.mimeType = 'audio/webm';
  }
  start() {}
  // The real MediaRecorder emits dataavailable events while recording and fires onstop only once
  // stop() is called; this fake collapses that into a single synchronous call, matching the plan's
  // suggested "a minimal fake emitting one dataavailable event with a fixed Blob on .stop()".
  stop() {
    this.ondataavailable?.({ data: new Blob(['fake audio'], { type: 'audio/webm' }) });
    this.onstop?.();
  }
}

function fakeStream() {
  return { getTracks: () => [{ stop: vi.fn() }] };
}

function renderInput(props = {}) {
  const onChange = vi.fn();
  const utils = render(<VoiceNarrativeInput sessionId="s1" value="" onChange={onChange} {...props} />);
  return { onChange, ...utils };
}

beforeEach(() => {
  global.MediaRecorder = FakeMediaRecorder;
  global.navigator.mediaDevices = { getUserMedia: vi.fn().mockResolvedValue(fakeStream()) };
});

it('shows the given value in the textarea and calls onChange when the patient types', () => {
  const { onChange } = renderInput({ value: 'My mother is alive.' });

  const textarea = screen.getByRole('textbox');
  expect(textarea).toHaveValue('My mother is alive.');

  fireEvent.change(textarea, { target: { value: 'My mother is alive and well.' } });
  expect(onChange).toHaveBeenCalledWith('My mother is alive and well.');
});

it('records audio, transcribes it, and fills the transcript into the textbox', async () => {
  vi.spyOn(client, 'transcribeAudio').mockResolvedValue({ transcript: 'My mother is alive.', degraded: false, degradedReason: null });
  const { onChange } = renderInput();

  fireEvent.click(screen.getByRole('button', { name: /record/i }));
  expect(await screen.findByRole('button', { name: /stop/i })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /stop/i }));

  await waitFor(() => expect(onChange).toHaveBeenCalledWith('My mother is alive.'));
  expect(client.transcribeAudio).toHaveBeenCalledWith('s1', expect.any(Blob));
});

it('shows a fallback message and leaves the textbox editable when transcription degrades', async () => {
  vi.spyOn(client, 'transcribeAudio').mockResolvedValue({ transcript: '', degraded: true, degradedReason: 'The local transcription model is not reachable.' });
  const { onChange } = renderInput();

  fireEvent.click(screen.getByRole('button', { name: /record/i }));
  fireEvent.click(await screen.findByRole('button', { name: /stop/i }));

  expect(await screen.findByText('The local transcription model is not reachable.')).toBeInTheDocument();
  expect(onChange).not.toHaveBeenCalled();
  expect(screen.getByRole('textbox')).not.toBeDisabled();
});

it('shows a fallback message when the transcribe request itself fails', async () => {
  vi.spyOn(client, 'transcribeAudio').mockRejectedValue(new client.ApiError(503, 'unreachable'));
  renderInput();

  fireEvent.click(screen.getByRole('button', { name: /record/i }));
  fireEvent.click(await screen.findByRole('button', { name: /stop/i }));

  expect(await screen.findByText(/you can type your answer instead/i)).toBeInTheDocument();
});

it('shows a fallback message immediately when the microphone is unavailable', async () => {
  global.navigator.mediaDevices.getUserMedia.mockRejectedValue(new Error('Permission denied'));
  renderInput();

  fireEvent.click(screen.getByRole('button', { name: /record/i }));

  expect(await screen.findByText(/you can type your answer instead/i)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /record/i })).toBeInTheDocument();
});

it('reports its own idle/recording/transcribing status outward via onStatusChange', async () => {
  let resolveTranscribe;
  vi.spyOn(client, 'transcribeAudio').mockReturnValue(new Promise((resolve) => { resolveTranscribe = resolve; }));
  const onStatusChange = vi.fn();
  renderInput({ onStatusChange });

  expect(onStatusChange).toHaveBeenLastCalledWith('idle');

  fireEvent.click(screen.getByRole('button', { name: /record/i }));
  await waitFor(() => expect(onStatusChange).toHaveBeenLastCalledWith('recording'));

  fireEvent.click(await screen.findByRole('button', { name: /stop/i }));
  await waitFor(() => expect(onStatusChange).toHaveBeenLastCalledWith('transcribing'));

  resolveTranscribe({ transcript: 'done', degraded: false, degradedReason: null });
  await waitFor(() => expect(onStatusChange).toHaveBeenLastCalledWith('idle'));
});
