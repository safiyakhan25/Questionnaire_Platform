import { useState } from 'react';
import VoiceNarrativeInput from '../components/VoiceNarrativeInput';
import NarrativeReviewPage from './NarrativeReviewPage';
import { Button } from '../components/base/buttons/button';
import { narrativeExtraction } from '../api/client';

const FALLBACK_MESSAGE = 'The local extraction model is unavailable - you can add family members using the form instead.';

// Phase 2 Ticket 7: the entry point for the whole-family narrative (Ticket 4/6). Nothing here is
// persisted - extraction only ever returns a draft (NarrativeExtractionDraft); the patient reviews
// and explicitly confirms it (NarrativeReviewPage) before anything is saved. onClose dismisses
// without saving anything; onConfirmed is only called once the review page's own confirm step has
// actually run (see its own header comment for what "confirmed" means here). Both steps render
// inline here - the sidebar entry point (TemplateView) pops this whole component into one popup, so
// the intake step and the review step both stay inside that same dialog throughout.
export default function NarrativeIntakePage({ sessionId, onClose, onConfirmed }) {
  const [narrative, setNarrative] = useState('');
  const [draft, setDraft] = useState(null);
  const [isExtracting, setIsExtracting] = useState(false);
  const [error, setError] = useState(null);
  const [voiceStatus, setVoiceStatus] = useState('idle');

  const handleExtract = async () => {
    setError(null);
    setIsExtracting(true);
    try {
      const result = await narrativeExtraction(sessionId, narrative);
      if (result.degraded) {
        setError(result.degradedReason || FALLBACK_MESSAGE);
      } else {
        setDraft(result);
      }
    } catch (err) {
      setError(err.message ?? FALLBACK_MESSAGE);
    } finally {
      setIsExtracting(false);
    }
  };

  if (draft) {
    return (
      <NarrativeReviewPage
        sessionId={sessionId}
        initialDraft={draft}
        onBack={() => setDraft(null)}
        onClose={onClose}
        onConfirmed={onConfirmed}
      />
    );
  }

  return (
    <div className="space-y-4">
      <h2 className="text-display-xs font-semibold text-primary">Describe yourself and your family in your own words</h2>
      <p className="text-sm text-primary">
        Tell us about yourself and your family members, and anything relevant to your health and
        theirs - who they are, how they're related to you, what you know about their health, and
        anything about your own health too. We'll turn this into entries you can review before
        anything is saved.
      </p>

      <VoiceNarrativeInput
        sessionId={sessionId}
        value={narrative}
        onChange={setNarrative}
        label="Your story"
        onStatusChange={setVoiceStatus}
      />

      {error && <p className="text-sm text-error-primary">{error}</p>}

      <div className="flex items-center gap-3">
        <Button
          type="button"
          color="primary"
          size="md"
          isDisabled={!narrative.trim() || voiceStatus !== 'idle'}
          isLoading={isExtracting}
          onClick={handleExtract}
        >
          Extract information
        </Button>
        <Button type="button" color="secondary" size="md" onClick={onClose}>
          Cancel
        </Button>
      </div>
    </div>
  );
}
