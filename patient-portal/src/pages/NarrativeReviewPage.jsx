import { useState } from 'react';
import { narrativeConfirm } from '../api/client';
import { RELATIONSHIP_TYPES, MATERNAL_PATERNAL_SIDES } from '../components/FamilyMemberHub';
import { Button } from '../components/base/buttons/button';
import { NativeSelect } from '../components/base/select/select-native';
import { Input } from '../components/base/input/input';
import { DateField } from '../components/SimpleFields';
import { displayValue, parseEditedValue, answerLabel } from './narrativeValue';

const DECEASED_OPTIONS = [
  { label: 'Unknown', value: '' },
  { label: 'Living', value: 'false' },
  { label: 'Deceased', value: 'true' },
];

let nextLocalId = 0;
const withLocalId = (item) => ({ ...item, _localId: `item-${nextLocalId++}` });

// Phase 2 Ticket 7: review, edit and explicitly confirm a narrative draft before anything is saved
// (Ticket 6's POST /narrative-confirm). "Confirmed" (onConfirmed) fires once at least one confirm
// call has returned - not only on full success - so the caller (e.g. FamilyMemberHub) knows to
// refresh its own family-member list; a review that still has retryable failures stays open so the
// patient can keep correcting and retrying without losing already-saved progress.
export default function NarrativeReviewPage({ sessionId, initialDraft, onBack, onClose, onConfirmed }) {
  const [probandAnswers, setProbandAnswers] = useState(() => initialDraft.probandAnswers.map(withLocalId));
  const [familyMembers, setFamilyMembers] = useState(() => initialDraft.familyMembers.map((fm) => withLocalId({
    ...fm,
    structuredAnswers: fm.structuredAnswers.map(withLocalId),
  })));
  const unmatchedFragments = initialDraft.unmatchedFragments ?? [];

  // itemRef -> {status: 'SUCCESS' | 'FAILED', createdId, reason}. Accumulates across every confirm
  // and retry call - once an item is SUCCESS it stays that way even though a later retry's response
  // doesn't mention it again (only the retried subset comes back each time).
  const [outcomes, setOutcomes] = useState({});
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState(null);
  const [hasConfirmedOnce, setHasConfirmedOnce] = useState(false);

  const statusOf = (itemRef) => outcomes[itemRef]?.status;
  const isLocked = (itemRef) => statusOf(itemRef) === 'SUCCESS';

  const updateProbandAnswer = (localId, patch) =>
    setProbandAnswers((prev) => prev.map((a) => (a._localId === localId ? { ...a, ...patch } : a)));
  const removeProbandAnswer = (localId) =>
    setProbandAnswers((prev) => prev.filter((a) => a._localId !== localId));

  const updateFamilyMember = (itemRef, patch) =>
    setFamilyMembers((prev) => prev.map((fm) => (fm.itemRef === itemRef ? { ...fm, ...patch } : fm)));
  const removeFamilyMember = (itemRef) =>
    setFamilyMembers((prev) => prev
      .filter((fm) => fm.itemRef !== itemRef)
      .map((fm) => (fm.scopeItemRef === itemRef ? { ...fm, scopeItemRef: null } : fm)));

  const updateStructuredAnswer = (fmItemRef, localId, patch) =>
    setFamilyMembers((prev) => prev.map((fm) => (fm.itemRef !== fmItemRef ? fm : {
      ...fm,
      structuredAnswers: fm.structuredAnswers.map((a) => (a._localId === localId ? { ...a, ...patch } : a)),
    })));
  const removeStructuredAnswer = (fmItemRef, localId) =>
    setFamilyMembers((prev) => prev.map((fm) => (fm.itemRef !== fmItemRef ? fm : {
      ...fm,
      structuredAnswers: fm.structuredAnswers.filter((a) => a._localId !== localId),
    })));

  // Resolves a family member's scopeItemRef for the wire: another item in THIS submission keeps
  // its itemRef (same-request resolution, Ticket 6), but a scope that already succeeded in an
  // earlier call isn't being resent - the backend only knows the real id for that one, never the
  // itemRef again (see NarrativeConfirmationService.resolveScope).
  const resolveScopeForWire = (scopeItemRef, includedItemRefs) => {
    if (!scopeItemRef) return null;
    if (includedItemRefs.has(scopeItemRef)) return scopeItemRef;
    const succeeded = outcomes[scopeItemRef];
    return succeeded?.status === 'SUCCESS' ? succeeded.createdId : scopeItemRef;
  };

  const toWireFamilyMember = (fm, includedItemRefs) => ({
    itemRef: fm.itemRef,
    label: fm.label,
    relationshipType: fm.relationshipType,
    maternalPaternalSide: fm.maternalPaternalSide,
    scopeItemRef: resolveScopeForWire(fm.scopeItemRef, includedItemRefs),
    deceased: fm.deceased,
    deceasedDateTime: fm.deceasedDateTime || null,
    causeOfDeath: fm.causeOfDeath || null,
    structuredAnswers: fm.structuredAnswers.map(({ answerKey, value }) => ({ answerKey, value })),
  });

  const submit = async (familyMembersToSend, probandAnswersToSend) => {
    setIsSubmitting(true);
    setSubmitError(null);
    const includedItemRefs = new Set(familyMembersToSend.map((fm) => fm.itemRef));
    try {
      const result = await narrativeConfirm(sessionId, {
        probandAnswers: probandAnswersToSend.map(({ answerKey, value }) => ({ answerKey, value })),
        familyMembers: familyMembersToSend.map((fm) => toWireFamilyMember(fm, includedItemRefs)),
      });
      setOutcomes((prev) => {
        const next = { ...prev };
        for (const outcome of result.outcomes) next[outcome.itemRef] = outcome;
        return next;
      });
      setHasConfirmedOnce(true);
      onConfirmed?.();
    } catch (err) {
      setSubmitError(err.message ?? 'This could not be saved - please try again.');
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleConfirm = () => submit(familyMembers, probandAnswers);

  const handleRetry = () => {
    const failedFamilyMembers = familyMembers.filter((fm) => statusOf(fm.itemRef) === 'FAILED');
    const failedProbandAnswers = probandAnswers.filter((a) => statusOf(`answer:${a.answerKey}`) === 'FAILED');
    submit(failedFamilyMembers, failedProbandAnswers);
  };

  const hasRetryableFailures = hasConfirmedOnce && (
    familyMembers.some((fm) => statusOf(fm.itemRef) === 'FAILED')
    || probandAnswers.some((a) => statusOf(`answer:${a.answerKey}`) === 'FAILED')
  );

  // A nested item (a family member's vital-status field or structured answer) that failed while
  // its own family member succeeded can't be retried in isolation - NarrativeConfirmationService
  // always creates a family member when asked to confirm one, so resending it would duplicate the
  // already-saved record. Shown as a badge plus a note instead; the fact can still be added
  // through the guided form for that person afterward.
  function NestedOutcome({ fmItemRef, answerKey }) {
    const outcome = outcomes[`${fmItemRef}:${answerKey}`];
    if (!outcome) return null;
    if (outcome.status === 'SUCCESS') return <OutcomeBadge outcome={outcome} />;
    return (
      <div className="flex items-center gap-2">
        <OutcomeBadge outcome={outcome} />
        <p className="text-sm text-error-primary">
          Could not save "{answerLabel(answerKey)}" ({outcome.reason}) - add it later from this person's own section.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between gap-3">
        <h2 className="text-display-xs font-semibold text-primary">Review before saving</h2>
        <Button type="button" color="link-gray" size="sm" onClick={onBack} isDisabled={isSubmitting}>
          ← Edit narrative
        </Button>
      </div>

      {unmatchedFragments.length > 0 && (
        <div className="rounded-xl border border-warning bg-warning-primary/10 p-4">
          <p className="mb-1 text-sm font-semibold text-primary">We couldn't match these to anyone:</p>
          <ul className="list-inside list-disc text-sm text-primary">
            {unmatchedFragments.map((fragment) => <li key={fragment}>{fragment}</li>)}
          </ul>
        </div>
      )}

      {probandAnswers.length > 0 && (
        <section>
          <h3 className="mb-2 text-sm font-semibold text-primary">About you</h3>
          <div className="space-y-2 rounded-xl border border-secondary bg-primary p-4">
            {probandAnswers.map((answer) => {
              const itemRef = `answer:${answer.answerKey}`;
              const locked = isLocked(itemRef);
              const outcome = outcomes[itemRef];
              return (
                <div key={answer._localId} className="flex items-start gap-3">
                  <Input
                    label={answerLabel(answer.answerKey)}
                    value={displayValue(answer.value)}
                    isDisabled={locked}
                    onChange={(value) => updateProbandAnswer(answer._localId, { value: parseEditedValue(value) })}
                  />
                  <div className="mt-6 flex items-center gap-2">
                    {outcome && <OutcomeBadge outcome={outcome} />}
                    {!locked && (
                      <Button type="button" color="link-gray" size="sm" onClick={() => removeProbandAnswer(answer._localId)}>
                        Remove
                      </Button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </section>
      )}

      {familyMembers.length > 0 && (
        <section>
          <h3 className="mb-2 text-sm font-semibold text-primary">Family members</h3>
          <div className="space-y-4">
            {familyMembers.map((fm) => {
              const locked = isLocked(fm.itemRef);
              const outcome = outcomes[fm.itemRef];
              return (
                <div key={fm._localId} data-testid={`family-member-${fm.itemRef}`} className="rounded-xl border border-secondary bg-primary p-4">
                  <div className="mb-3 flex items-center justify-between gap-3">
                    <span className="text-sm font-semibold text-primary">{fm.label || fm.relationshipType}</span>
                    <div className="flex items-center gap-2">
                      {outcome && <OutcomeBadge outcome={outcome} />}
                      {!locked && (
                        <Button type="button" color="link-gray" size="sm" onClick={() => removeFamilyMember(fm.itemRef)}>
                          Remove
                        </Button>
                      )}
                    </div>
                  </div>

                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <NativeSelect
                      label="Relationship"
                      value={fm.relationshipType}
                      disabled={locked}
                      onChange={(e) => updateFamilyMember(fm.itemRef, { relationshipType: e.target.value })}
                      options={RELATIONSHIP_TYPES.map((type) => ({ label: type, value: type }))}
                    />
                    <NativeSelect
                      label="Side"
                      value={fm.maternalPaternalSide}
                      disabled={locked}
                      onChange={(e) => updateFamilyMember(fm.itemRef, { maternalPaternalSide: e.target.value })}
                      options={MATERNAL_PATERNAL_SIDES.map((side) => ({ label: side, value: side }))}
                    />
                    <NativeSelect
                      label="Related to"
                      value={fm.scopeItemRef ?? ''}
                      disabled={locked}
                      onChange={(e) => updateFamilyMember(fm.itemRef, { scopeItemRef: e.target.value || null })}
                      options={[
                        { label: 'You', value: '' },
                        ...familyMembers
                          .filter((other) => other.itemRef !== fm.itemRef)
                          .map((other) => ({ label: other.label || other.relationshipType, value: other.itemRef })),
                      ]}
                    />
                    <div className="flex items-end gap-2">
                      <NativeSelect
                        label="Living or deceased"
                        value={fm.deceased == null ? '' : String(fm.deceased)}
                        disabled={locked}
                        onChange={(e) => updateFamilyMember(fm.itemRef, { deceased: e.target.value === '' ? null : e.target.value === 'true' })}
                        options={DECEASED_OPTIONS}
                      />
                      <div className="mb-2"><NestedOutcome fmItemRef={fm.itemRef} answerKey="deceased" /></div>
                    </div>
                  </div>

                  {fm.deceased === true && (
                    <div className="mt-3 grid grid-cols-1 gap-3 sm:grid-cols-2">
                      <div className="flex items-start gap-3">
                        <DateField
                          label="Date of death"
                          value={(fm.deceasedDateTime || '').slice(0, 10)}
                          onChange={(value) => updateFamilyMember(fm.itemRef, { deceasedDateTime: value ? `${value}T00:00:00` : null })}
                        />
                        <div className="mt-6"><NestedOutcome fmItemRef={fm.itemRef} answerKey="deceased_date_time" /></div>
                      </div>
                      <div className="flex items-start gap-3">
                        <Input
                          label="Cause of death"
                          value={fm.causeOfDeath || ''}
                          isDisabled={locked}
                          onChange={(value) => updateFamilyMember(fm.itemRef, { causeOfDeath: value })}
                        />
                        <div className="mt-6"><NestedOutcome fmItemRef={fm.itemRef} answerKey="cause_of_death" /></div>
                      </div>
                    </div>
                  )}

                  {fm.structuredAnswers.length > 0 && (
                    <div className="mt-3 space-y-2 border-t border-secondary pt-3">
                      {fm.structuredAnswers.map((answer) => (
                        <div key={answer._localId} className="flex items-start gap-3">
                          <Input
                            label={answerLabel(answer.answerKey)}
                            value={displayValue(answer.value)}
                            isDisabled={locked}
                            onChange={(value) => updateStructuredAnswer(fm.itemRef, answer._localId, { value: parseEditedValue(value) })}
                          />
                          <div className="mt-6 flex items-center gap-2">
                            <NestedOutcome fmItemRef={fm.itemRef} answerKey={answer.answerKey} />
                            {!locked && (
                              <Button
                                type="button"
                                color="link-gray"
                                size="sm"
                                onClick={() => removeStructuredAnswer(fm.itemRef, answer._localId)}
                              >
                                Remove
                              </Button>
                            )}
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </section>
      )}

      {submitError && <p className="text-sm text-error-primary">{submitError}</p>}

      <div className="flex items-center gap-3">
        {!hasConfirmedOnce ? (
          <Button type="button" color="primary" size="md" isLoading={isSubmitting} onClick={handleConfirm}>
            Confirm and save
          </Button>
        ) : (
          <>
            {hasRetryableFailures && (
              <Button type="button" color="primary" size="md" isLoading={isSubmitting} onClick={handleRetry}>
                Retry failed items
              </Button>
            )}
            <Button type="button" color="secondary" size="md" onClick={onClose}>
              Done
            </Button>
          </>
        )}
        {!hasConfirmedOnce && (
          <Button type="button" color="secondary" size="md" onClick={onClose} isDisabled={isSubmitting}>
            Cancel
          </Button>
        )}
      </div>
    </div>
  );
}

function OutcomeBadge({ outcome }) {
  if (outcome.status === 'SUCCESS') {
    return <span className="rounded-full bg-success-primary/10 px-2 py-0.5 text-xs font-medium text-success-primary">Saved</span>;
  }
  return (
    <span className="rounded-full bg-error-primary/10 px-2 py-0.5 text-xs font-medium text-error-primary" title={outcome.reason}>
      Failed
    </span>
  );
}
