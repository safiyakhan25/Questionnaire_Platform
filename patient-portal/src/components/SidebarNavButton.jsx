import { Button } from './base/buttons/button';
import { Tooltip } from './base/tooltip/tooltip';

// A nav row for the assessment sidebar (see TemplateView.jsx) - rendered on the solid brand-green
// panel, so Button's own (light-background-assuming) colors are overridden with `!important`: white
// at rest, and - to match nonstopio.com's own nav links - a solid white pill with brand-green text
// and icon on hover/focus, rather than the faint `hover:bg-white/10` treatment used elsewhere.
// `tooltip` is optional supporting text shown under `label` (or `tooltipTitle`, if given) once
// hovered/focused, for rows whose on-screen label is now too short to explain itself.
export default function SidebarNavButton({ icon, label, tooltip, tooltipTitle, tooltipPlacement = 'right', onClick, className = '' }) {
  const button = (
    <Button
      type="button"
      color="tertiary"
      size="md"
      iconLeading={icon}
      className={`h-auto w-full min-w-0 justify-start gap-3 text-base! font-medium whitespace-normal! text-white! *:data-icon:text-white! *:data-text:min-w-0 hover:bg-white! hover:text-brand-secondary! hover:shadow-xs focus-visible:bg-white! focus-visible:text-brand-secondary! hover:*:data-icon:text-brand-secondary! focus-visible:*:data-icon:text-brand-secondary! ${className}`}
      onClick={onClick}
    >
      {label}
    </Button>
  );

  if (!tooltip) return button;

  return (
    <Tooltip title={tooltipTitle ?? label} description={tooltip} placement={tooltipPlacement}>
      {button}
    </Tooltip>
  );
}
