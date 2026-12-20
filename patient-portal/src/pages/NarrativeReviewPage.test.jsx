import { render, screen, within, fireEvent, waitFor } from '@testing-library/react';
import { vi } from 'vitest';
import NarrativeReviewPage from './NarrativeReviewPage';
import * as client from '../api/client';

function draft(overrides = {}) {
  return {
    probandAnswers: [{ answerKey: 'first_name', value: 'Jane' }],
    familyMembers: [
      {
        itemRef: 'fm-1', label: 'my mother', relationshipType: 'MOTHER', maternalPaternalSide: 'UNKNOWN',
        scopeItemRef: null, deceased: null, deceasedDateTime: null, causeOfDeath: null, structuredAnswers: [],
      },
      {
        itemRef: 'fm-2', label: "her mother", relationshipType: 'GRANDMOTHER', maternalPaternalSide: 'MATERNAL',
        scopeItemRef: 'fm-1', deceased: true, deceasedDateTime: '2020-01-01T00:00:00', causeOfDeath: 'cancer',
        structuredAnswers: [{ answerKey: 'diseases', value: 'breast cancer' }],
      },
    ],
    unmatchedFragments: ['my brother'],
    degraded: false,
    degradedReason: null,
    ...overrides,
  };
}

function renderPage(props = {}) {
  const onBack = vi.fn();
  const onClose = vi.fn();
  const onConfirmed = vi.fn();
  const utils = render(
    <NarrativeReviewPage sessionId="s1" initialDraft={draft()} onBack={onBack} onClose={onClose} onConfirmed={onConfirmed} {...props} />
  );
  return { onBack, onClose, onConfirmed, ...utils };
}

it('renders proband answers, family members and unmatched fragments from the draft', () => {
  renderPage();

  expect(screen.getByLabelText(/first name/i)).toHaveValue('Jane');
  expect(within(screen.getByTestId('family-member-fm-1')).getByText('my mother')).toBeInTheDocument();
  expect(within(screen.getByTestId('family-member-fm-2')).getByText('her mother')).toBeInTheDocument();
  expect(screen.getByText('my brother')).toBeInTheDocument();
});

it('confirms the full draft on first submit, sending the proband answer and both family members', async () => {
  vi.spyOn(client, 'narrativeConfirm').mockResolvedValue({
    outcomes: [
      { itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'resp-1', reason: null },
      { itemRef: 'fm-1', status: 'SUCCESS', createdId: 'uuid-1', reason: null },
      { itemRef: 'fm-2', status: 'SUCCESS', createdId: 'uuid-2', reason: null },
      { itemRef: 'fm-2:deceased', status: 'SUCCESS', createdId: 'resp-2', reason: null },
      { itemRef: 'fm-2:deceased_date_time', status: 'SUCCESS', createdId: 'resp-3', reason: null },
      { itemRef: 'fm-2:cause_of_death', status: 'SUCCESS', createdId: 'resp-4', reason: null },
      { itemRef: 'fm-2:diseases', status: 'SUCCESS', createdId: 'resp-5', reason: null },
    ],
  });
  const { onConfirmed } = renderPage();

  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));

  await waitFor(() => expect(client.narrativeConfirm).toHaveBeenCalled());
  expect(client.narrativeConfirm).toHaveBeenCalledWith('s1', {
    probandAnswers: [{ answerKey: 'first_name', value: 'Jane' }],
    familyMembers: [
      {
        itemRef: 'fm-1', label: 'my mother', relationshipType: 'MOTHER', maternalPaternalSide: 'UNKNOWN',
        scopeItemRef: null, deceased: null, deceasedDateTime: null, causeOfDeath: null, structuredAnswers: [],
      },
      {
        itemRef: 'fm-2', label: "her mother", relationshipType: 'GRANDMOTHER', maternalPaternalSide: 'MATERNAL',
        scopeItemRef: 'fm-1', deceased: true, deceasedDateTime: '2020-01-01T00:00:00', causeOfDeath: 'cancer',
        structuredAnswers: [{ answerKey: 'diseases', value: 'breast cancer' }],
      },
    ],
  });
  expect(await screen.findAllByText('Saved')).toHaveLength(7);
  expect(onConfirmed).toHaveBeenCalled();
});

it('retrying only resends failed items, resolving a dependency on an already-saved item by its real id', async () => {
  vi.spyOn(client, 'narrativeConfirm').mockResolvedValueOnce({
    outcomes: [
      { itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'resp-1', reason: null },
      { itemRef: 'fm-1', status: 'SUCCESS', createdId: 'uuid-1', reason: null },
      { itemRef: 'fm-2', status: 'FAILED', createdId: null, reason: 'duplicate' },
    ],
  });
  renderPage();

  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));
  await screen.findByRole('button', { name: /retry failed items/i });

  client.narrativeConfirm.mockResolvedValueOnce({
    outcomes: [{ itemRef: 'fm-2', status: 'SUCCESS', createdId: 'uuid-2', reason: null }],
  });
  fireEvent.click(screen.getByRole('button', { name: /retry failed items/i }));

  await waitFor(() => expect(client.narrativeConfirm).toHaveBeenCalledTimes(2));
  expect(client.narrativeConfirm).toHaveBeenNthCalledWith(2, 's1', {
    probandAnswers: [],
    familyMembers: [
      {
        itemRef: 'fm-2', label: "her mother", relationshipType: 'GRANDMOTHER', maternalPaternalSide: 'MATERNAL',
        // fm-1 already succeeded and isn't part of this retry batch - resolved to its real id.
        scopeItemRef: 'uuid-1', deceased: true, deceasedDateTime: '2020-01-01T00:00:00', causeOfDeath: 'cancer',
        structuredAnswers: [{ answerKey: 'diseases', value: 'breast cancer' }],
      },
    ],
  });
});

it('removing a family member clears a sibling scoped to it back to "You"', () => {
  renderPage();

  expect(within(screen.getByTestId('family-member-fm-2')).getByLabelText(/related to/i)).toHaveValue('fm-1');

  fireEvent.click(within(screen.getByTestId('family-member-fm-1')).getByRole('button', { name: /^remove$/i }));

  expect(screen.queryByTestId('family-member-fm-1')).not.toBeInTheDocument();
  expect(within(screen.getByTestId('family-member-fm-2')).getByLabelText(/related to/i)).toHaveValue('');
});

it('shows Done instead of Confirm once a confirm call has happened, and it closes the review', async () => {
  vi.spyOn(client, 'narrativeConfirm').mockResolvedValue({
    outcomes: [
      { itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'r1', reason: null },
      { itemRef: 'fm-1', status: 'SUCCESS', createdId: 'u1', reason: null },
      { itemRef: 'fm-2', status: 'SUCCESS', createdId: 'u2', reason: null },
      { itemRef: 'fm-2:deceased', status: 'SUCCESS', createdId: 'r2', reason: null },
      { itemRef: 'fm-2:deceased_date_time', status: 'SUCCESS', createdId: 'r3', reason: null },
      { itemRef: 'fm-2:cause_of_death', status: 'SUCCESS', createdId: 'r4', reason: null },
      { itemRef: 'fm-2:diseases', status: 'SUCCESS', createdId: 'r5', reason: null },
    ],
  });
  const { onClose } = renderPage();

  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));
  const doneButton = await screen.findByRole('button', { name: /^done$/i });
  expect(screen.queryByRole('button', { name: /confirm and save/i })).not.toBeInTheDocument();

  fireEvent.click(doneButton);
  expect(onClose).toHaveBeenCalled();
});

it('shows a non-retryable note for a structured answer that failed under an already-saved family member', async () => {
  vi.spyOn(client, 'narrativeConfirm').mockResolvedValue({
    outcomes: [
      { itemRef: 'answer:first_name', status: 'SUCCESS', createdId: 'r1', reason: null },
      { itemRef: 'fm-1', status: 'SUCCESS', createdId: 'u1', reason: null },
      { itemRef: 'fm-2', status: 'SUCCESS', createdId: 'u2', reason: null },
      { itemRef: 'fm-2:deceased', status: 'SUCCESS', createdId: 'r2', reason: null },
      { itemRef: 'fm-2:deceased_date_time', status: 'SUCCESS', createdId: 'r3', reason: null },
      { itemRef: 'fm-2:cause_of_death', status: 'SUCCESS', createdId: 'r4', reason: null },
      { itemRef: 'fm-2:diseases', status: 'FAILED', createdId: null, reason: "No question exists with answerKey 'diseases'" },
    ],
  });
  renderPage();

  fireEvent.click(screen.getByRole('button', { name: /confirm and save/i }));

  expect(await screen.findByText(/could not save "diseases"/i)).toBeInTheDocument();
  // Not offered as a retryable failure - every item that succeeded, so no retry button at all.
  expect(screen.queryByRole('button', { name: /retry failed items/i })).not.toBeInTheDocument();
});
