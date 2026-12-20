import { useState } from 'react';
import { templateNarrativeExtraction, narrativeConfirmAnswers } from '../api/client';
import { displayValue, parseEditedValue, answerLabel } from '../pages/narrativeValue';
import VoiceNarrativeInput from './VoiceNarrativeInput';
import { Button } from './base/buttons/button';
import { Input } from './base/input/input';
import { Tooltip } from './base/tooltip/tooltip';

const FALLBACK_MESSAGE = 'The local extraction model is unavailable - you can fill in the fields above instead.';

let nextLocalId = 0;
const withLocalId = (item) => ({ ...item, _localId: `item-${nextLocalId++}` });

// Phase 2 Ticket 8: a floating alternative to answering this template's own questions one at a
// time - the patient can instead describe this person in a paragraph or by voice and have it fill
// in the template's fields directly, narrower than the whole-family narrative (Ticket 7) in every
// way that matters: the subject and the candidate fields are both already known from context (this
// template's own live questions), so there's no entity/relationship ambiguity, and confirmation
// (narrativeConfirmAnswers) has no field through which it could create a family member or
// relationship - "answers-only" by construction, not by convention.
export default function TemplateNarrativeBox({ sessionId, templateId, familyMemberId, onAnswersConfirmed }) {
  const [isOpen, setIsOpen] = useState(false);
  const [narrative, setNarrative] = useState('');
  const [isExtracting, setIsExtracting] = useState(false);
  const [extractError, setExtractError] = useState(null);
  const [voiceStatus, setVoiceStatus] = useState('idle');
  const isRecordingOrTranscribing = voiceStatus !== 'idle';

  const [answers, setAnswers] = useState(null);
  const [outOfScopeFragments, setOutOfScopeFragments] = useState([]);
  const [outcomes, setOutcomes] = useState({});
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState(null);
  const [hasConfirmedOnce, setHasConfirmedOnce] = useState(false);

  const reset = () => {
    setNarrative('');
    setAnswers(null);
    setOutOfScopeFragments([]);
    setOutcomes({});
    setExtractError(null);
    setSubmitError(null);
    setHasConfirmedOnce(false);
    setVoiceStatus('idle');
  };

  const handleExtract = async () => {
    setExtractError(null);
    setIsExtracting(true);
    try {
      const draft = await templateNarrativeExtraction(sessionId, templateId, familyMemberId, narrative);
      if (draft.degraded) {
        setExtractError(draft.degradedReason || FALLBACK_MESSAGE);
      } else {
        setAnswers(draft.answers.map(withLocalId));
        setOutOfScopeFragments(draft.outOfScopeFragments ?? []);
      }
    } catch (err) {
      setExtractError(err.message ?? FALLBACK_MESSAGE);
    } finally {
      setIsExtracting(false);
    }
  };

  const updateAnswer = (localId, patch) =>
    setAnswers((prev) => prev.map((a) => (a._localId === localId ? { ...a, ...patch } : a)));
  const removeAnswer = (localId) =>
    setAnswers((prev) => prev.filter((a) => a._localId !== localId));

  const submit = async (answersToSend) => {
    setIsSubmitting(true);
    setSubmitError(null);
    try {
      const result = await narrativeConfirmAnswers(sessionId, {
        familyMemberId,
        answers: answersToSend.map(({ answerKey, value }) => ({ answerKey, value })),
      });
      setOutcomes((prev) => {
        const next = { ...prev };
        for (const outcome of result.outcomes) next[outcome.itemRef] = outcome;
        return next;
      });
      setHasConfirmedOnce(true);
      onAnswersConfirmed?.();
    } catch (err) {
      setSubmitError(err.message ?? 'This could not be saved - please try again.');
    } finally {
      setIsSubmitting(false);
    }
  };

  const statusOf = (answerKey) => outcomes[`answer:${answerKey}`]?.status;
  const handleConfirm = () => submit(answers);
  const handleRetry = () => submit(answers.filter((a) => statusOf(a.answerKey) === 'FAILED'));
  const hasRetryableFailures = hasConfirmedOnce && answers.some((a) => statusOf(a.answerKey) === 'FAILED');

  // Fixed to the viewport's bottom-right corner (not inline in the template's own flow) so it stays
  // reachable regardless of scroll position on a long template - a floating widget, same idea as a
  // chat bubble. z-30 keeps it below the app's modals (PedigreeViewerModal/RemainingItemsModal/the
  // narrative review modal all render above it) but above ordinary page content.
  if (!isOpen) {
    return (
      <div className="fixed bottom-4 right-4 z-30">
        <Tooltip
          title="Describe this section"
          description="Describe this person in your own words instead of answering each question - we'll fill in what we can from it."
          placement="top"
        >
          <Button type="button" color="primary" size="md" className="shadow-lg" onClick={() => setIsOpen(true)}>
            Describe this section
          </Button>
        </Tooltip>
      </div>
    );
  }

  return (
    <div className="fixed bottom-4 right-4 z-30 max-h-[70vh] w-80 max-w-[90vw] space-y-4 overflow-y-auto rounded-xl border border-secondary bg-primary p-4 shadow-lg">
      <div className="flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-primary">Describe this section</h3>
        <Button type="button" color="link-gray" size="sm" onClick={() => { setIsOpen(false); reset(); }}>
          Close
        </Button>
      </div>

      {answers === null ? (
        <>
          <p className="text-sm text-primary">
            Describe this person in your own words instead of answering each question below - we'll fill in what we can from it.
          </p>
          <VoiceNarrativeInput
            sessionId={sessionId}
            value={narrative}
            onChange={setNarrative}
            label="Describe this person"
            onStatusChange={setVoiceStatus}
          />
          {extractError && <p className="text-sm text-error-primary">{extractError}</p>}
          <Button
            type="button"
            color="primary"
            size="sm"
            isDisabled={!narrative.trim() || isRecordingOrTranscribing}
            isLoading={isExtracting}
            onClick={handleExtract}
          >
            Extract information
          </Button>
        </>
      ) : (
        <>
          {outOfScopeFragments.length > 0 && (
            <div className="rounded-xl border border-warning bg-warning-primary/10 p-3">
              <p className="mb-1 text-sm font-semibold text-primary">We couldn't match these to a field on this page:</p>
              <ul className="list-inside list-disc text-sm text-primary">
                {outOfScopeFragments.map((fragment) => <li key={fragment}>{fragment}</li>)}
              </ul>
            </div>
          )}

          {answers.length === 0 ? (
            <p className="text-sm text-primary">Nothing to extract from that note.</p>
          ) : (
            <div className="space-y-2 rounded-xl border border-secondary bg-primary p-3">
              {answers.map((answer) => {
                const outcome = outcomes[`answer:${answer.answerKey}`];
                const locked = outcome?.status === 'SUCCESS';
                return (
                  <div key={answer._localId} className="flex items-start gap-3">
                    <Input
                      label={answerLabel(answer.answerKey)}
                      value={displayValue(answer.value)}
                      isDisabled={locked}
                      onChange={(value) => updateAnswer(answer._localId, { value: parseEditedValue(value) })}
                    />
                    <div className="mt-6 flex items-center gap-2">
                      {outcome && (
                        outcome.status === 'SUCCESS' ? (
                          <span className="rounded-full bg-success-primary/10 px-2 py-0.5 text-xs font-medium text-success-primary">Saved</span>
                        ) : (
                          <span
                            className="rounded-full bg-error-primary/10 px-2 py-0.5 text-xs font-medium text-error-primary"
                            title={outcome.reason}
                          >
                            Failed
                          </span>
                        )
                      )}
                      {!locked && (
                        <Button type="button" color="link-gray" size="sm" onClick={() => removeAnswer(answer._localId)}>
                          Remove
                        </Button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {submitError && <p className="text-sm text-error-primary">{submitError}</p>}

          <div className="flex items-center gap-3">
            {!hasConfirmedOnce ? (
              answers.length > 0 && (
                <Button type="button" color="primary" size="sm" isLoading={isSubmitting} onClick={handleConfirm}>
                  Confirm and save
                </Button>
              )
            ) : (
              hasRetryableFailures && (
                <Button type="button" color="primary" size="sm" isLoading={isSubmitting} onClick={handleRetry}>
                  Retry failed items
                </Button>
              )
            )}
            <Button type="button" color="secondary" size="sm" onClick={reset}>
              Start over
            </Button>
          </div>
        </>
      )}
    </div>
  );
}
