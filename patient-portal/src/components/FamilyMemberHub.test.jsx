import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { vi } from 'vitest';
import FamilyMemberHub from './FamilyMemberHub';
import * as client from '../api/client';

it('shows a loading indicator until the family member list resolves', async () => {
  let resolveFetch;
  vi.spyOn(client, 'getFamilyMembers').mockReturnValue(new Promise((resolve) => { resolveFetch = resolve; }));

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);
  expect(screen.getByText('Loading...')).toBeInTheDocument();

  resolveFetch([]);
  await waitFor(() => expect(screen.queryByText('Loading...')).not.toBeInTheDocument());
});

it('fetches and renders previously added family members, each with a Continue button', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([
    { id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'FATHER' }] },
  ]);

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);

  expect(await screen.findByRole('button', { name: /Continue.*FATHER/i })).toBeInTheDocument();
});

it('submitting the add form only adds to the list - it does not call onContinue', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([]);
  const created = { id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'MOTHER' }] };
  const addSpy = vi.spyOn(client, 'addFamilyMember').mockResolvedValue(created);
  const onContinue = vi.fn();

  render(<FamilyMemberHub sessionId="s1" onContinue={onContinue} />);

  fireEvent.change(await screen.findByLabelText(/^Relationship/), { target: { value: 'MOTHER' } });
  fireEvent.change(screen.getByLabelText(/^Side/), { target: { value: 'MATERNAL' } });
  fireEvent.click(screen.getByText('Add family member'));

  await waitFor(() => expect(addSpy).toHaveBeenCalledWith('s1', { relationshipType: 'MOTHER', maternalPaternalSide: 'MATERNAL', scopeId: null }));
  expect(onContinue).not.toHaveBeenCalled();
});

it('offers a "related to" picker defaulting to the proband, listing already-added family members, and sends the chosen scopeId', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([
    { id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'MOTHER' }] },
  ]);
  const addSpy = vi.spyOn(client, 'addFamilyMember').mockResolvedValue({ id: 'fm2', roles: [] });

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);
  await screen.findByRole('button', { name: /Continue.*MOTHER/i });

  const relatedToSelect = screen.getByLabelText(/^Related to/);
  expect(within(relatedToSelect).getByRole('option', { name: 'Proband' })).toBeInTheDocument();
  expect(within(relatedToSelect).getByRole('option', { name: 'MOTHER' })).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText(/^Relationship/), { target: { value: 'GRANDFATHER' } });
  fireEvent.change(relatedToSelect, { target: { value: 'fm1' } });
  fireEvent.click(screen.getByText('Add family member'));

  await waitFor(() => expect(addSpy).toHaveBeenCalledWith('s1', { relationshipType: 'GRANDFATHER', maternalPaternalSide: 'MATERNAL', scopeId: 'fm1' }));
});

it('clicking Continue on a row calls onContinue with that family member\'s id and label', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([
    { id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'FATHER' }] },
  ]);
  const onContinue = vi.fn();

  render(<FamilyMemberHub sessionId="s1" onContinue={onContinue} />);
  fireEvent.click(await screen.findByRole('button', { name: /Continue.*FATHER/i }));

  expect(onContinue).toHaveBeenCalledWith('fm1', 'FATHER');
});

it('a failed add shows an error instead of silently doing nothing', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([]);
  vi.spyOn(client, 'addFamilyMember').mockRejectedValue(new client.ApiError(409,
    'A family member with relationshipType MOTHER already exists for scope p1'));

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);
  fireEvent.click(await screen.findByText('Add family member'));

  expect(await screen.findByText(/already exists for scope/)).toBeInTheDocument();
});

it('removing a family member calls deleteFamilyMember and refreshes the list', async () => {
  const getSpy = vi.spyOn(client, 'getFamilyMembers')
    .mockResolvedValueOnce([{ id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'FATHER' }] }])
    .mockResolvedValueOnce([]);
  const deleteSpy = vi.spyOn(client, 'deleteFamilyMember').mockResolvedValue(null);

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);
  fireEvent.click(await screen.findByLabelText(/Remove.*FATHER/i));

  await waitFor(() => expect(deleteSpy).toHaveBeenCalledWith('s1', 'fm1'));
  await waitFor(() => expect(getSpy).toHaveBeenCalledTimes(2));
});

it('a family member who already has answers cannot be removed, and the rejection is shown', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([
    { id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'FATHER' }] },
  ]);
  vi.spyOn(client, 'deleteFamilyMember').mockRejectedValue(
    new client.ApiError(409, 'Family member fm1 already has recorded answers and cannot be deleted'));

  render(<FamilyMemberHub sessionId="s1" onContinue={vi.fn()} />);
  fireEvent.click(await screen.findByLabelText(/Remove.*FATHER/i));

  expect(await screen.findByText(/already has recorded answers/)).toBeInTheDocument();
});

it('refetches the roster when refreshKey changes, without needing to remount', async () => {
  const getSpy = vi.spyOn(client, 'getFamilyMembers')
    .mockResolvedValueOnce([])
    .mockResolvedValueOnce([{ id: 'fm1', roles: [{ scopeId: 'p1', relationshipType: 'BROTHER' }] }]);

  const { rerender } = render(<FamilyMemberHub sessionId="s1" refreshKey={0} onContinue={vi.fn()} />);
  await waitFor(() => expect(getSpy).toHaveBeenCalledTimes(1));
  expect(screen.queryByRole('button', { name: /Continue.*BROTHER/i })).not.toBeInTheDocument();

  rerender(<FamilyMemberHub sessionId="s1" refreshKey={1} onContinue={vi.fn()} />);

  await waitFor(() => expect(getSpy).toHaveBeenCalledTimes(2));
  expect(await screen.findByRole('button', { name: /Continue.*BROTHER/i })).toBeInTheDocument();
});

it('renders prevSlot and nextSlot next to the add-family-member submit button, when provided', async () => {
  vi.spyOn(client, 'getFamilyMembers').mockResolvedValue([]);

  render(
    <FamilyMemberHub
      sessionId="s1"
      onContinue={vi.fn()}
      prevSlot={<button type="button">Previous</button>}
      nextSlot={<button type="button">Next</button>}
    />,
  );

  expect(await screen.findByRole('button', { name: 'Previous' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Next' })).toBeInTheDocument();
});
