import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { LayoutLeft, MessageChatCircle, GitBranch02 } from '@untitledui/icons';
import QuestionField from './QuestionField';
import VisitedTemplatesNav from './VisitedTemplatesNav';
import FamilyMemberHub from './FamilyMemberHub';
import TemplateNarrativeBox from './TemplateNarrativeBox';
import PedigreeViewerModal from './PedigreeViewerModal';
import SidebarNavButton from './SidebarNavButton';
import { Button } from './base/buttons/button';
import { Tooltip } from './base/tooltip/tooltip';
import { ModalOverlay, Modal, Dialog } from './application/modals/modal';
import NarrativeIntakePage from '../pages/NarrativeIntakePage';
import { getCurrentTemplate, submitAnswer, nextTemplate, resumeAtTemplate } from '../api/client';

function globalNarrativeUsedKey(sessionId) {
  return `qp_global_narrative_used_${sessionId}`;
}

function wasGlobalNarrativeUsed(sessionId) {
  try {
    return localStorage.getItem(globalNarrativeUsedKey(sessionId)) === 'true';
  } catch {
    return false;
  }
}

export default function TemplateView({ sessionId, familyMemberId, subjectLabel, onCompleted, onFamilyMemberPassEnded, onBackToFamilyMembers, onContinueFamilyMember }) {
  const [template, setTemplate] = useState(null);
  const [nextError, setNextError] = useState(null);
  const [answerError, setAnswerError] = useState(null);
  const [showPedigreeViewer, setShowPedigreeViewer] = useState(false);
  // The templateIds visited so far on this subject's own walk (push on every forward/jump move,
  // pop on Previous) - lets a "Previous" button undo one step without the backend needing its own
  // concept of "the template before this one" (the fixed template order can branch via skip-logic,
  // so "previous in the list" isn't always "the one the user was just on").
  const [history, setHistory] = useState([]);
  // The sidebar's whole-family narrative button (moved here from a FamilyMemberHub-only button so
  // it's reachable from every template, not just the hub) - shown until the proband has confirmed
  // at least one narrative through it, then hidden for the rest of this session (localStorage, same
  // "seen once" pattern AssessmentPage already uses for the onboarding walkthrough).
  const [hasUsedGlobalNarrative, setHasUsedGlobalNarrative] = useState(() => wasGlobalNarrativeUsed(sessionId));
  // Just a small button in the sidebar - clicking it pops the whole type-or-record-then-review flow
  // into its own popup rather than taking up permanent sidebar space.
  const [isGlobalNarrativeOpen, setIsGlobalNarrativeOpen] = useState(false);
  // Remounts the popup's contents (clearing its own internal state) each time it's reopened, so a
  // narrative/draft left over from a previous open (e.g. after Cancel) never reappears.
  const [globalNarrativeKey, setGlobalNarrativeKey] = useState(0);
  // Collapsible sidebar (ChatGPT-style) - a toggle button next to the brand link shrinks it down to
  // just that toggle, hiding the nav/action buttons rather than squeezing them into an icon-only rail
  // (none of them have icon equivalents today).
  const [isSidebarCollapsed, setIsSidebarCollapsed] = useState(false);
  // Bumped whenever a whole-family narrative is confirmed, so FamilyMemberHub (which fetches its
  // own roster once on mount) refetches immediately - otherwise a member added via narrative while
  // the hub is already on screen only ever showed up after navigating away and back.
  const [familyMemberHubRefreshKey, setFamilyMemberHubRefreshKey] = useState(0);
  // Bumped whenever sessionId/familyMemberId changes, so a response from a request started
  // under a previous subject can never overwrite the template for the subject now on screen.
  const requestTokenRef = useRef(0);
  // Chains every submitAnswer call for this subject onto the previous one, so tabbing through
  // several fields fast never has two submitAnswer requests in flight at once for the same
  // subject - the backend's row lock would just make the second one wait anyway, but queuing
  // client-side avoids piling up blocked requests and keeps "answer saved" ordering predictable.
  const answerQueueRef = useRef(Promise.resolve());
  // Which (familyMemberId, templateId) pairs have had a narrative described (text or voice) at
  // least once - required-but-empty fields only get the red "Required" highlight on a template
  // once its own narrative box has been used, not from the moment the template first loads.
  const [describedTemplateKeys, setDescribedTemplateKeys] = useState(() => new Set());
  const markTemplateDescribed = (key) =>
    setDescribedTemplateKeys((prev) => (prev.has(key) ? prev : new Set(prev).add(key)));

  const refresh = () => {
    const token = requestTokenRef.current;
    return getCurrentTemplate(sessionId, familyMemberId).then((result) => {
      if (requestTokenRef.current === token) setTemplate(result);
    });
  };

  useEffect(() => {
    setHasUsedGlobalNarrative(wasGlobalNarrativeUsed(sessionId));
  }, [sessionId]);

  const markGlobalNarrativeUsed = () => {
    try {
      localStorage.setItem(globalNarrativeUsedKey(sessionId), 'true');
    } catch {
      // Best-effort only - worst case the box reappears next load, which is harmless.
    }
    setHasUsedGlobalNarrative(true);
  };

  useEffect(() => {
    requestTokenRef.current += 1;
    answerQueueRef.current = Promise.resolve();
    setTemplate(null);
    setNextError(null);
    setAnswerError(null);
    setHistory([]);
    setDescribedTemplateKeys(new Set());
    refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sessionId, familyMemberId]);

  if (!template) return <div className="p-4">Loading...</div>;

  const handleAnswerChange = (questionId, value) => {
    const token = requestTokenRef.current;
    setAnswerError(null);
    // Chain onto whatever's already queued for this subject, rather than firing immediately -
    // this is what actually prevents two submitAnswer calls from overlapping client-side.
    answerQueueRef.current = answerQueueRef.current
      .catch(() => {})
      .then(async () => {
        try {
          await submitAnswer(sessionId, { questionId, value, familyMemberId });
          if (requestTokenRef.current === token) await refresh();
        } catch (err) {
          if (requestTokenRef.current === token) setAnswerError(err.message ?? 'Your last answer could not be saved.');
        }
      });
  };

  const handleNext = async () => {
    const token = requestTokenRef.current;
    setNextError(null);
    try {
      const result = await nextTemplate(sessionId, familyMemberId);
      if (requestTokenRef.current !== token) return;
      if (result.completed && result.familyMemberId == null) {
        // The whole session is done - only the proband's own walk exhausting sets this.
        onCompleted();
        return;
      }
      if (result.completed) {
        // Just this family member's own pass finished - the proband's position was never
        // touched by it, so there's nothing to "return" to, just step back to the hub.
        onFamilyMemberPassEnded();
        return;
      }
      setHistory((h) => [...h, template.templateId]);
      setTemplate(result);
    } catch (err) {
      if (requestTokenRef.current !== token) return;
      if (err.status === 409) {
        setNextError(err.message);
      } else {
        throw err;
      }
    }
  };

  const handlePrevious = async () => {
    if (history.length === 0) return;
    const token = requestTokenRef.current;
    const previousTemplateId = history[history.length - 1];
    setNextError(null);
    try {
      const result = await resumeAtTemplate(sessionId, previousTemplateId, familyMemberId);
      if (requestTokenRef.current !== token) return;
      setHistory((h) => h.slice(0, -1));
      setTemplate(result);
    } catch (err) {
      if (requestTokenRef.current !== token) return;
      setNextError(err.message ?? 'Could not go back to the previous section.');
    }
  };

  // Jumping via the sidebar is also a step worth undoing with Previous, same as a forward Next.
  const handleResumed = (result) => {
    if (template?.templateId != null) setHistory((h) => [...h, template.templateId]);
    setTemplate(result);
  };

  return (
    <div className="md:flex md:items-start">
      {isSidebarCollapsed ? (
        // Closed state has no green band at all - just the toggle plus the two action buttons,
        // each its own floating circular button (icon-only Buttons are circles already, via the
        // shared `data-icon-only` padding/rounded-full styles in button.tsx), directly on the
        // page background.
        <div className="m-4 flex flex-col items-center gap-3 md:m-0 md:h-screen md:sticky md:top-0 md:flex-col md:p-6">
          <Button
            type="button"
            color="primary"
            size="md"
            iconLeading={LayoutLeft}
            aria-label="Expand sidebar"
            className="shadow-md *:data-icon:text-white! hover:*:data-icon:text-white!"
            onClick={() => setIsSidebarCollapsed(false)}
          />
          {/* Pinned to the bottom (md:mt-auto), same spot these two sit in when the sidebar is open. */}
          <div className="flex flex-col items-center gap-3 md:mt-auto">
            {!hasUsedGlobalNarrative && (
              <Tooltip
                title="Describe yourself & family"
                description="Tell us about yourself and your family in your own words - we'll automatically fill in matching answers across your assessment."
                placement="right"
              >
                <Button
                  type="button"
                  color="primary"
                  size="md"
                  iconLeading={MessageChatCircle}
                  aria-label="Describe yourself & family"
                  className="shadow-md *:data-icon:text-white! hover:*:data-icon:text-white!"
                  onClick={() => setIsGlobalNarrativeOpen(true)}
                />
              </Tooltip>
            )}
            <Tooltip
              title="Pedigree Viewer"
              description="See a family tree diagram built automatically from the family members and relationships recorded so far."
              placement="right"
            >
              <Button
                type="button"
                color="primary"
                size="md"
                iconLeading={GitBranch02}
                aria-label="Pedigree Viewer"
                className="shadow-md *:data-icon:text-white! hover:*:data-icon:text-white!"
                onClick={() => setShowPedigreeViewer(true)}
              />
            </Tooltip>
          </div>
        </div>
      ) : (
        // Flush to the viewport's left and top edges on desktop (no page padding wraps this column,
        // and no app-wide navbar sits above it) - a card with its own margin on mobile, where
        // there's no "left of the sidebar" to be flush against. Carries the app's own brand heading
        // at its top, since this is the only place in the app that still has one.
        <div className="m-4 overflow-x-hidden rounded-xl p-4 md:m-0 md:w-60 md:shrink-0 md:rounded-none md:p-6 md:sticky md:top-0 md:h-screen md:flex md:flex-col bg-linear-to-b from-brand-solid to-utility-brand-700">
          <div className="mb-5 flex w-full items-center justify-between gap-2 border-b border-white/15 pb-4">
            <Link to="/" className="min-w-0 flex-1 truncate font-display text-display-sm font-semibold text-white">
              QP
            </Link>
            <Button
              type="button"
              color="tertiary"
              size="sm"
              iconLeading={LayoutLeft}
              aria-label="Collapse sidebar"
              className="shrink-0 text-white! *:data-icon:text-white! hover:bg-white! hover:text-brand-secondary! hover:*:data-icon:text-brand-secondary!"
              onClick={() => setIsSidebarCollapsed(true)}
            />
          </div>

          <div className="w-full min-w-0 overflow-x-hidden md:min-h-0 md:flex-1 md:overflow-y-auto">
            <VisitedTemplatesNav
              sessionId={sessionId}
              familyMemberId={familyMemberId}
              refreshKey={`${familyMemberId}:${template.templateCode}`}
              onResumed={handleResumed}
            />
          </div>

          {/* Pinned to the bottom (md:mt-auto). */}
          <div className="mt-4 w-full space-y-1 border-t border-white/15 pt-4 md:mt-auto">
            {!hasUsedGlobalNarrative && (
              <SidebarNavButton
                icon={MessageChatCircle}
                label="Describe"
                tooltipTitle="Describe yourself & family"
                tooltip="Tell us about yourself and your family in your own words - we'll automatically fill in matching answers across your assessment."
                onClick={() => setIsGlobalNarrativeOpen(true)}
              />
            )}
            <SidebarNavButton
              icon={GitBranch02}
              label="Pedigree Viewer"
              tooltip="See a family tree diagram built automatically from the family members and relationships recorded so far."
              onClick={() => setShowPedigreeViewer(true)}
            />
          </div>
        </div>
      )}

      <div className="relative isolate overflow-hidden p-4 md:flex-1 md:min-w-0 md:p-8">
        {/* Echoes the home page's brand wash, anchored to the right edge here so the two pages
            don't feel like duplicates of each other. */}
        <div aria-hidden="true" className="pointer-events-none absolute inset-y-0 right-0 -z-10 w-100 overflow-hidden">
          <div className="absolute inset-0 bg-linear-to-l from-brand-primary to-transparent" />
        </div>

        {familyMemberId != null && (
          <div className="mb-4 flex items-center justify-between gap-3 rounded-xl border border-secondary bg-secondary px-4 py-3 text-sm">
            <span className="text-primary">You are now answering for: {subjectLabel}</span>
            <Button type="button" color="link-gray" size="sm" onClick={onBackToFamilyMembers}>
              ← Back to Family Members
            </Button>
          </div>
        )}

        {template.completed ? (
          <p className="text-primary">This assessment is complete. Select a section on the left to review or edit it.</p>
        ) : template.templateCode === 'FAMILY_MEMBER_HUB' ? (
          <FamilyMemberHub
            sessionId={sessionId}
            refreshKey={familyMemberHubRefreshKey}
            onContinue={onContinueFamilyMember}
            prevSlot={
              history.length > 0 && (
                <Button type="button" color="secondary" size="md" onClick={handlePrevious}>
                  Previous
                </Button>
              )
            }
            nextSlot={
              <Button color="primary" size="md" onClick={handleNext}>
                Next
              </Button>
            }
          />
        ) : (
          <>
            <h2 className="mb-6 font-display text-display-sm font-semibold text-brand-secondary">{template.templateName ?? template.templateCode}</h2>

            {(template.questions ?? []).map((question) => (
              <QuestionField
                key={question.id}
                question={question}
                onChange={(value) => handleAnswerChange(question.id, value)}
                sessionId={sessionId}
                familyMemberId={familyMemberId}
                highlightMissing={describedTemplateKeys.has(`${familyMemberId}:${template.templateId}`)}
              />
            ))}

            {answerError && <p className="mb-4 text-sm text-error-primary">{answerError}</p>}

            <TemplateNarrativeBox
              key={`${familyMemberId}:${template.templateId}`}
              sessionId={sessionId}
              templateId={template.templateId}
              familyMemberId={familyMemberId}
              onAnswersConfirmed={() => {
                markTemplateDescribed(`${familyMemberId}:${template.templateId}`);
                refresh();
              }}
            />
          </>
        )}

        {nextError && <p className="mb-4 text-sm text-error-primary">{nextError}</p>}

        {template.templateCode !== 'FAMILY_MEMBER_HUB' && !template.completed && (
          <div className="mt-2 flex items-center gap-3">
            {history.length > 0 && (
              <Button type="button" color="secondary" size="md" onClick={handlePrevious}>
                Previous
              </Button>
            )}
            <Button color="primary" size="md" onClick={handleNext}>
              Next
            </Button>
          </div>
        )}
      </div>

      {showPedigreeViewer && (
        <PedigreeViewerModal sessionId={sessionId} onClose={() => setShowPedigreeViewer(false)} />
      )}

      {isGlobalNarrativeOpen && (
        <ModalOverlay
          isOpen
          isDismissable
          onOpenChange={(isOpen) => {
            if (isOpen) return;
            setIsGlobalNarrativeOpen(false);
            setGlobalNarrativeKey((k) => k + 1);
          }}
        >
          <Modal className="max-w-2xl">
            <Dialog className="p-4">
              <NarrativeIntakePage
                key={globalNarrativeKey}
                sessionId={sessionId}
                onClose={() => {
                  setIsGlobalNarrativeOpen(false);
                  setGlobalNarrativeKey((k) => k + 1);
                }}
                onConfirmed={() => {
                  markGlobalNarrativeUsed();
                  refresh();
                  setFamilyMemberHubRefreshKey((k) => k + 1);
                }}
              />
            </Dialog>
          </Modal>
        </ModalOverlay>
      )}
    </div>
  );
}
