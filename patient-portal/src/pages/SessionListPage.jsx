import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ChevronDown, ClipboardCheck, Plus, Trash01 } from '@untitledui/icons';
import { getSessions, startAssessment, deleteSession } from '../api/client';
import { Button } from '../components/base/buttons/button';
import { Badge } from '../components/base/badges/badges';
import { FeaturedIcon } from '../components/foundations/featured-icon/featured-icon';
import { BackgroundPattern } from '../components/shared-assets/background-patterns';
import { EmptyState } from '../components/application/empty-state/empty-state';
import { ModalOverlay, Modal, Dialog } from '../components/application/modals/modal';

function formatStartedAt(value) {
  if (!value) return null;
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return null;
  return date.toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' });
}

function StatCard({ value, label }) {
  return (
    <div className="flex min-w-32 flex-1 flex-col items-center gap-0.5 rounded-2xl border border-secondary bg-primary px-5 py-3 text-center shadow-xs sm:flex-none">
      <span className="font-display text-display-xs font-semibold text-brand-primary">{value}</span>
      <span className="text-sm text-primary">{label}</span>
    </div>
  );
}

const INITIAL_VISIBLE = 4;
const LOAD_MORE_STEP = 7;

export default function SessionListPage() {
  const [sessions, setSessions] = useState(null);
  const [loadError, setLoadError] = useState(null);
  const [actionError, setActionError] = useState(null);
  const [pendingDelete, setPendingDelete] = useState(null);
  const [deleting, setDeleting] = useState(false);
  const [visibleCount, setVisibleCount] = useState(INITIAL_VISIBLE);
  const navigate = useNavigate();

  const refresh = () => {
    getSessions().then(
      (result) => {
        setSessions(result);
        setVisibleCount(INITIAL_VISIBLE);
        setLoadError(null);
      },
      (err) => setLoadError(err.message ?? 'Could not load your sessions.'),
    );
  };

  useEffect(() => {
    refresh();
  }, []);

  const openSession = async (session) => {
    setActionError(null);
    try {
      if (session.status === 'COMPLETED') {
        navigate(`/completion/${session.sessionId}`);
        return;
      }
      const started = await startAssessment({ sessionId: session.sessionId });
      navigate(`/assessment/${started.sessionId}`);
    } catch (err) {
      setActionError(err.message ?? 'This session could not be opened.');
    }
  };

  const startNewSession = async () => {
    setActionError(null);
    try {
      const started = await startAssessment({ sessionId: null });
      navigate(`/assessment/${started.sessionId}`);
    } catch (err) {
      setActionError(err.message ?? 'A new session could not be started.');
    }
  };

  const confirmDelete = async () => {
    const session = pendingDelete;
    if (!session) return;
    setDeleting(true);
    setActionError(null);
    try {
      await deleteSession(session.sessionId);
      setPendingDelete(null);
      refresh();
    } catch (err) {
      setActionError(err.message ?? 'This session could not be deleted.');
    } finally {
      setDeleting(false);
    }
  };

  if (loadError) {
    return (
      <div className="flex min-h-screen items-center justify-center p-4">
        <div className="w-full max-w-md rounded-2xl border border-secondary bg-primary p-8 text-center shadow-lg">
          <p className="mb-4 text-sm text-error-primary">{loadError}</p>
          <Button type="button" color="primary" onClick={refresh}>
            Try again
          </Button>
        </div>
      </div>
    );
  }

  if (!sessions) return <div className="p-8 text-primary">Loading...</div>;

  const completedCount = sessions.filter((session) => session.status === 'COMPLETED').length;
  const visibleSessions = sessions.slice(0, visibleCount);
  const remainingCount = sessions.length - visibleSessions.length;

  return (
    <div className="relative isolate overflow-hidden">
      {/* Decorative brand backdrop, echoing nonstopio.com's soft mint wash and concentric rings. */}
      <div aria-hidden="true" className="pointer-events-none absolute inset-x-0 top-0 -z-10 h-100 overflow-hidden">
        <div className="absolute inset-0 bg-linear-to-b from-brand-primary to-transparent" />
        <BackgroundPattern pattern="circle" size="lg" className="absolute -top-40 -right-40 text-utility-brand-200" />
        <BackgroundPattern pattern="circle" size="md" className="absolute -bottom-24 -left-24 text-utility-brand-100" />
      </div>

      <div className="mx-auto max-w-3xl p-4 md:p-8">
        <div className="mb-8 pt-4">
          <span className="mb-3 inline-flex items-center rounded-full bg-primary px-3 py-1 text-xs font-semibold tracking-wide text-brand-secondary uppercase ring-1 ring-brand ring-inset">
            Genetic Family Health Questionnaire
          </span>
          <div className="flex flex-col gap-4 md:flex-row md:items-end md:justify-between">
            <div>
              <h1 className="text-display-xs font-semibold text-primary">Your assessments</h1>
              <p className="mt-1 max-w-md text-md text-primary">Pick up where you left off, or start a new family health assessment.</p>
            </div>
            <Button onClick={startNewSession} color="primary" size="lg" iconLeading={Plus}>
              Start new session
            </Button>
          </div>
        </div>

        {sessions.length > 0 && (
          <div className="mb-8 flex flex-wrap gap-3">
            <StatCard value={sessions.length} label="Total assessments" />
            <StatCard value={sessions.length - completedCount} label="In progress" />
            <StatCard value={completedCount} label="Completed" />
          </div>
        )}

        {actionError && <p className="mb-4 text-sm text-error-primary">{actionError}</p>}

        {sessions.length === 0 ? (
          <EmptyState>
            <EmptyState.Header>
              <EmptyState.FeaturedIcon color="brand" icon={ClipboardCheck} />
            </EmptyState.Header>
            <EmptyState.Content>
              <EmptyState.Title>No assessments yet</EmptyState.Title>
              <EmptyState.Description>Start your first assessment to begin.</EmptyState.Description>
            </EmptyState.Content>
          </EmptyState>
        ) : (
          <ul className="flex flex-col gap-3">
            {visibleSessions.map((session) => {
              const isCompleted = session.status === 'COMPLETED';
              const startedLabel = formatStartedAt(session.startedAt);
              return (
                <li
                  key={session.sessionId}
                  className="flex items-center gap-4 rounded-2xl border border-secondary bg-primary p-4 shadow-xs transition-all hover:border-brand hover:shadow-md"
                >
                  <FeaturedIcon color={isCompleted ? 'success' : 'brand'} theme="light" icon={ClipboardCheck} size="md" />
                  <button
                    type="button"
                    className="flex min-w-0 flex-1 flex-col items-start text-left outline-brand focus-visible:outline-2 focus-visible:outline-offset-2"
                    onClick={() => openSession(session)}
                  >
                    <span className="truncate font-semibold text-primary">{session.displayName}</span>
                    {startedLabel && <span className="text-sm text-primary">Started {startedLabel}</span>}
                  </button>
                  <Badge color={isCompleted ? 'success' : 'brand'} size="sm">
                    {isCompleted ? 'Completed' : 'In progress'}
                  </Badge>
                  <Button
                    type="button"
                    color="tertiary-destructive"
                    size="sm"
                    iconLeading={Trash01}
                    onClick={() => setPendingDelete(session)}
                    aria-label={`Delete ${session.displayName}`}
                  >
                    Delete
                  </Button>
                </li>
              );
            })}
          </ul>
        )}

        {remainingCount > 0 && (
          <div className="mt-4 flex flex-col items-center gap-1 border-t border-secondary pt-4">
            <Button
              type="button"
              color="secondary"
              size="md"
              iconTrailing={ChevronDown}
              onClick={() => setVisibleCount((count) => Math.min(count + LOAD_MORE_STEP, sessions.length))}
            >
              Load more
            </Button>
            <span className="text-sm text-primary">
              {remainingCount} more assessment{remainingCount === 1 ? '' : 's'}
            </span>
          </div>
        )}

        {pendingDelete && (
          <ModalOverlay isOpen isDismissable onOpenChange={(isOpen) => !isOpen && !deleting && setPendingDelete(null)}>
            <Modal className="max-w-md">
              <Dialog className="p-6" aria-label="Confirm deletion">
                <h2 className="mb-2 text-lg font-semibold text-primary">Delete this session?</h2>
                <p className="mb-6 text-sm text-primary">
                  This permanently deletes "{pendingDelete.displayName}" and everything recorded for it - all family
                  members, answers, and relationships. This cannot be undone.
                </p>
                <div className="flex justify-end gap-3">
                  <Button type="button" color="secondary" size="md" isDisabled={deleting} onClick={() => setPendingDelete(null)}>
                    Cancel
                  </Button>
                  <Button type="button" color="primary-destructive" size="md" isLoading={deleting} onClick={confirmDelete}>
                    Delete
                  </Button>
                </div>
              </Dialog>
            </Modal>
          </ModalOverlay>
        )}
      </div>
    </div>
  );
}
