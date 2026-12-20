import { useEffect, useState } from 'react';
import { getVisitedTemplates, resumeAtTemplate } from '../api/client';
import SidebarNavButton from './SidebarNavButton';

export default function VisitedTemplatesNav({ sessionId, familyMemberId, onResumed, refreshKey }) {
  const [templates, setTemplates] = useState([]);
  const [error, setError] = useState(null);

  useEffect(() => {
    getVisitedTemplates(sessionId, familyMemberId).then(
      (result) => {
        setTemplates(result);
        setError(null);
      },
      (err) => setError(err.message ?? 'This list could not be loaded.'),
    );
  }, [sessionId, familyMemberId, refreshKey]);

  const handleClick = async (templateId) => {
    setError(null);
    try {
      const result = await resumeAtTemplate(sessionId, templateId, familyMemberId);
      onResumed(result);
    } catch (err) {
      setError(err.message ?? 'Could not go back to that section.');
    }
  };

  // Rendered on the solid brand-green sidebar panel (see TemplateView.jsx) - shares
  // SidebarNavButton with the action rows below it, so every clickable row in the sidebar gets the
  // same hover treatment (a solid white pill with brand-green text), not just the two action rows.
  return (
    <nav className="mb-4 w-full">
      <h3 className="mb-3 text-base font-semibold tracking-wide text-white/70 uppercase">Go back and edit</h3>
      {error && <p className="mb-2 text-base text-white/90">{error}</p>}
      <ul className="space-y-1">
        {templates.map((t) => (
          <li key={t.templateId} className="flex min-w-0 items-center gap-2">
            <SidebarNavButton label={t.templateName} onClick={() => handleClick(t.templateId)} />
            {t.completionPercentage != null && (
              <span className="shrink-0 text-sm tabular-nums text-white/70" title={`${t.completionPercentage}% of required questions answered`}>
                {t.completionPercentage}%
              </span>
            )}
          </li>
        ))}
      </ul>
    </nav>
  );
}
