import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { vi, beforeEach } from 'vitest';
import SessionListPage from './SessionListPage';
import * as client from '../api/client';

const renderPage = () =>
  render(
    <MemoryRouter>
      <SessionListPage />
    </MemoryRouter>
  );

beforeEach(() => {
  vi.restoreAllMocks();
});

it('fetches and renders each session by its display name', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([
    { sessionId: 's1', displayName: 'Safiya', status: 'IN_PROGRESS', startedAt: '2026-10-30T00:00:00' },
    { sessionId: 's2', displayName: 'Unnamed - started 2026-10-29', status: 'IN_PROGRESS', startedAt: '2026-10-29T00:00:00' },
  ]);

  renderPage();

  expect(await screen.findByText('Safiya')).toBeInTheDocument();
  expect(screen.getByText('Unnamed - started 2026-10-29')).toBeInTheDocument();
});

it('clicking an in-progress session resumes it and navigates into the assessment', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([
    { sessionId: 's1', displayName: 'Safiya', status: 'IN_PROGRESS', startedAt: '2026-10-30T00:00:00' },
  ]);
  const startSpy = vi.spyOn(client, 'startAssessment').mockResolvedValue({ sessionId: 's1' });

  renderPage();
  fireEvent.click(await screen.findByText('Safiya'));

  await waitFor(() => expect(startSpy).toHaveBeenCalledWith({ sessionId: 's1' }));
});

it('clicking a completed session does not call startAssessment', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([
    { sessionId: 's1', displayName: 'Safiya', status: 'COMPLETED', startedAt: '2026-10-30T00:00:00' },
  ]);
  const startSpy = vi.spyOn(client, 'startAssessment');

  renderPage();
  fireEvent.click(await screen.findByText('Safiya'));

  await waitFor(() => expect(screen.getByText('Safiya')).toBeInTheDocument());
  expect(startSpy).not.toHaveBeenCalled();
});

it('"Start new session" calls startAssessment with no sessionId', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([]);
  const startSpy = vi.spyOn(client, 'startAssessment').mockResolvedValue({ sessionId: 'new-session' });

  renderPage();
  fireEvent.click(await screen.findByText('Start new session'));

  await waitFor(() => expect(startSpy).toHaveBeenCalledWith({ sessionId: null }));
});

it('a failed session list fetch shows an error with a retry button', async () => {
  vi.spyOn(client, 'getSessions').mockRejectedValue(new client.ApiError(500, 'Server is down'));

  renderPage();

  expect(await screen.findByText('Server is down')).toBeInTheDocument();
  expect(screen.getByText('Try again')).toBeInTheDocument();
});

it('deleting a session asks for confirmation, then calls deleteSession and refreshes the list', async () => {
  const getSpy = vi.spyOn(client, 'getSessions')
    .mockResolvedValueOnce([{ sessionId: 's1', displayName: 'Safiya', status: 'IN_PROGRESS', startedAt: '2026-10-30T00:00:00' }])
    .mockResolvedValueOnce([]);
  const deleteSpy = vi.spyOn(client, 'deleteSession').mockResolvedValue(null);

  renderPage();
  fireEvent.click(await screen.findByLabelText('Delete Safiya'));

  expect(await screen.findByText('Delete this session?')).toBeInTheDocument();
  fireEvent.click(screen.getAllByText('Delete')[screen.getAllByText('Delete').length - 1]);

  await waitFor(() => expect(deleteSpy).toHaveBeenCalledWith('s1'));
  await waitFor(() => expect(getSpy).toHaveBeenCalledTimes(2));
});

it('cancelling the delete confirmation does not call deleteSession', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([
    { sessionId: 's1', displayName: 'Safiya', status: 'IN_PROGRESS', startedAt: '2026-10-30T00:00:00' },
  ]);
  const deleteSpy = vi.spyOn(client, 'deleteSession');

  renderPage();
  fireEvent.click(await screen.findByLabelText('Delete Safiya'));
  fireEvent.click(await screen.findByText('Cancel'));

  await waitFor(() => expect(screen.queryByText('Delete this session?')).not.toBeInTheDocument());
  expect(deleteSpy).not.toHaveBeenCalled();
});

it('a failed deleteSession call shows an error instead of silently doing nothing', async () => {
  vi.spyOn(client, 'getSessions').mockResolvedValue([
    { sessionId: 's1', displayName: 'Safiya', status: 'IN_PROGRESS', startedAt: '2026-10-30T00:00:00' },
  ]);
  vi.spyOn(client, 'deleteSession').mockRejectedValue(new client.ApiError(500, 'Delete failed'));

  renderPage();
  fireEvent.click(await screen.findByLabelText('Delete Safiya'));
  fireEvent.click(screen.getAllByText('Delete')[screen.getAllByText('Delete').length - 1]);

  expect(await screen.findByText('Delete failed')).toBeInTheDocument();
});
