import { useEffect, useRef, useState } from 'react';
import { transcribeAudio } from '../api/client';
import { Button } from './base/buttons/button';
import { TextArea } from './base/textarea/textarea';

const FALLBACK_MESSAGE = 'Voice transcription is unavailable - you can type your answer instead.';

// Phase 2 Ticket 5's "partial frontend": MediaRecorder capture plus an editable transcript/typed-
// text box, standalone so a later page (Ticket 7's NarrativeIntakePage, which also needs Ticket 6)
// can compose it. `value`/`onChange` make this a controlled textarea - typing and a successful
// transcription both just set the same text, so a failed recording never blocks typing (the
// acceptance criterion: on failure, the patient can switch to typed input without losing anything).
// Never persists the recorded audio itself: the Blob is built only to upload, nothing keeps a
// reference to it (or creates an object URL for it) once transcribeAudio's request is sent, and the
// microphone stream's tracks are stopped as soon as recording ends - there is nothing left to clean
// up on this side (see docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md §7.1).
// onStatusChange (optional) reports this component's own 'idle' | 'recording' | 'transcribing'
// status outward - a parent that also offers an "Extract information" action needs it disabled
// while a recording is in progress (a missed "Stop" click followed by an Extract click could
// otherwise let a transcript that arrives afterward silently overwrite text the patient already
// reviewed/edited).
export default function VoiceNarrativeInput({ sessionId, value, onChange, label = 'Describe yourself and your family', onStatusChange }) {
  const [status, setStatus] = useState('idle');
  const [error, setError] = useState(null);
  const mediaRecorderRef = useRef(null);
  const streamRef = useRef(null);
  const chunksRef = useRef([]);

  useEffect(() => {
    onStatusChange?.(status);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [status]);

  useEffect(() => {
    return () => {
      streamRef.current?.getTracks().forEach((track) => track.stop());
    };
  }, []);

  const startRecording = async () => {
    setError(null);
    let stream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch {
      setError(FALLBACK_MESSAGE);
      return;
    }

    streamRef.current = stream;
    chunksRef.current = [];
    const recorder = new MediaRecorder(stream);
    recorder.ondataavailable = (event) => {
      if (event.data.size > 0) chunksRef.current.push(event.data);
    };
    recorder.onstop = () => handleRecordingStopped(recorder.mimeType);
    mediaRecorderRef.current = recorder;
    recorder.start();
    setStatus('recording');
  };

  const stopRecording = () => {
    mediaRecorderRef.current?.stop();
  };

  const handleRecordingStopped = async (mimeType) => {
    streamRef.current?.getTracks().forEach((track) => track.stop());
    streamRef.current = null;

    const audioBlob = new Blob(chunksRef.current, { type: mimeType || 'audio/webm' });
    chunksRef.current = [];
    setStatus('transcribing');

    try {
      const result = await transcribeAudio(sessionId, audioBlob);
      if (result.degraded) {
        setError(result.degradedReason || FALLBACK_MESSAGE);
      } else {
        onChange(result.transcript);
      }
    } catch {
      setError(FALLBACK_MESSAGE);
    } finally {
      setStatus('idle');
    }
  };

  return (
    <div className="flex flex-col gap-2">
      <div className="flex items-center gap-2">
        {status !== 'recording' ? (
          <Button
            type="button"
            color="primary"
            size="sm"
            isDisabled={status === 'transcribing'}
            isLoading={status === 'transcribing'}
            onClick={startRecording}
          >
            Record
          </Button>
        ) : (
          <Button type="button" color="primary-destructive" size="sm" onClick={stopRecording}>
            Stop recording
          </Button>
        )}
        {status === 'recording' && <span className="text-sm text-primary">Recording...</span>}
        {status === 'transcribing' && <span className="text-sm text-primary">Transcribing...</span>}
      </div>
      {error && <p className="text-sm text-error-primary">{error}</p>}
      <TextArea label={label} value={value} onChange={onChange} placeholder="Type or record your answer" rows={6} />
    </div>
  );
}
