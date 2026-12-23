# QuestionnairePlatform — Implementation Roadmap

> Upcoming development phases and milestone sequencing. For full task-by-task detail, see
> `docs/superpowers/plans/2026-11-12-pedigree-first-intake.md`. For the architecture decisions
> behind this roadmap, see `docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md`
> and `docs/PROJECT_OVERVIEW.md`.

## How to read this

Milestones are grouped by what they deliver, not by calendar time — this team's velocity isn't
assumed here, so no dates are committed. Each milestone lists its relative size (S/M/L), what it
depends on, and what becomes demoable once it's done. Milestones within the same phase that have
no dependency on each other can run in parallel if more than one person is available.

---

## Phase 1 — Complete

Answers-first intake → structured clinical capture → pedigree export/viewer → post-completion
editing. Shipped. No further work planned here unless a regression or a new Phase 2 interaction
requires touching it.

---

## Phase 2 — Pedigree-first intake (in progress)

**Goal:** patient describes their family in free text → AI extracts a reviewable draft → patient
confirms → only the clinically-relevant gaps left get asked, instead of the full questionnaire.

### Milestone 2.1 — Gap-detection foundation (Size: M)
**Depends on:** nothing — can start immediately, independent of every other 2.x milestone.
**Delivers:** `missingAnswerKeys` extracted from `validateTemplateCompletion`; new
`GET /{sessionId}/remaining-items` endpoint + DTOs; `AssessmentService.remainingItems()`.
**Demoable at completion:** hitting the new endpoint for an existing session returns an accurate
list of what's actually still missing, honoring every existing visibility rule.
**Maps to:** Plan Tasks 1-2.

### Milestone 2.2 — Remaining-items UI (Size: S)
**Depends on:** 2.1 (needs the endpoint).
**Delivers:** `getRemainingItems` client function, `RemainingItemsModal.jsx`, the new button in
`TemplateView.jsx` wired to the existing subject-switch callback.
**Demoable at completion:** a patient can open "what's left to answer" from any screen and jump
straight to a missing item.
**Maps to:** Plan Tasks 3-4.

### Milestone 2.3 — Content restructuring (Size: S, config-only)
**Depends on:** nothing — pure dev-DB admin-content changes, no code dependency on 2.1/2.2.
**Delivers:** workflows reordered so tree-building precedes medical history; new vital-status/
relevance-flag questions seeded; `GENDER_TRANSITION`/`ASSISTED_REPRODUCTION` visibility tightened.
**Demoable at completion:** a fresh session visibly front-loads family-tree questions before
medical-history content.
**Maps to:** Plan Tasks 5-7.
**Note:** existing `IN_PROGRESS` dev/test sessions become stale once this ships (pre-production
data only — documented as "wipe test sessions," not migrated).

### Milestone 2.4 — Local AI extraction service (Size: L)
**Depends on:** nothing code-wise (standalone service, same independence `PedigreeDiagramService`
already has) — but needs Ollama + `qwen2.5:7b` available in the target environment before this
milestone can be demoed end-to-end.
**Delivers:** `FamilyNarrativeExtractionService` calling a locally-hosted Ollama instance with
JSON-schema-constrained output; `NarrativeExtractionDraft`/`DraftFamilyMember`/
`DraftStructuredAnswer` DTOs; `POST /{sessionId}/narrative-extraction`; graceful degradation on any
Ollama failure.
**Demoable at completion:** posting a sample narrative returns a structured draft via the API
(no UI yet) — including an `unmatchedFragments` entry for a deliberately ambiguous reference like
"my brother."
**Maps to:** Plan Task 8.
**Highest-judgment work in this phase** — the exact prompt and JSON schema need real iteration
against sample narratives, not a one-shot build. Budget time for this explicitly; it's the one
milestone where "looks done" and "is actually good enough" can diverge.

### Milestone 2.4a — Local speech-to-text (Size: M)
**Depends on:** nothing code-wise — standalone service, same shape as 2.4's Ollama integration, but
needs whisper.cpp available in the target environment before it can be demoed past its unit tests.
**Delivers:** `SpeechToTextService` forwarding audio to a locally-hosted whisper.cpp instance;
`POST /{sessionId}/transcribe`; browser `MediaRecorder` capture wired into `NarrativeIntakePage`;
graceful degradation (fall back to typed input) on any whisper.cpp failure. Finalized in the
architecture review as in-scope for this phase — explicitly *not* the browser's own speech-
recognition API, which defaults to cloud transcription on most browsers.
**Demoable at completion:** recording a short voice narrative produces an editable transcript that
feeds into 2.4's extraction unchanged.
**Maps to:** Plan Task 9.

### Milestone 2.5 — Backend confirmation orchestration (Size: L)
**Depends on:** 2.4 (needs a draft shape to confirm).
**Delivers:** `NarrativeConfirmationService` and `POST /{sessionId}/narrative-confirm` — replaces
the originally-assumed "frontend walks the draft and calls existing endpoints directly" approach,
which the architecture review found unsafe: `FamilyMemberService.create()` already auto-creates
most parent/child/spouse relationship rows internally, so correct persistence needs dependency-
ordered family-member creation (a drafted person's `scopeId` can reference another drafted person
not yet persisted) and explicit-vs-auto-linked relationship awareness only the backend can safely
own. Non-transactional orchestrator calling each already-`@Transactional` service method directly;
per-item `{itemRef, status, createdId, reason}` outcome; retry resubmits only the failed subset.
**Demoable at completion:** confirming a draft with one deliberately-duplicate relationship item
shows that item failing while every independent item still persists correctly.
**Maps to:** Plan Task 11.

### Milestone 2.6 — Narrative intake + review UI (Size: M)
**Depends on:** 2.4, 2.4a, 2.5 (needs the extraction, transcription, and confirmation endpoints to call).
**Delivers:** `NarrativeIntakePage.jsx` (free-text + voice entry) and `NarrativeReviewPage.jsx`
(review/edit/confirm — persists only on explicit confirm, via the new `narrative-confirm` endpoint,
with per-item failure display and retry-the-failed-subset).
**Demoable at completion:** full narrative-in (typed or spoken) → review → confirm → real family
members and answers created flow, end to end, including a visible retry after a deliberate
per-item failure.
**Maps to:** Plan Tasks 10, 12.

### Milestone 2.7 — Per-template narrative box (Size: M)
**Depends on:** 2.4 (reuses `FamilyNarrativeExtractionService`), 2.5 (reuses
`NarrativeConfirmationService`, restricted to answer items for one subject).
**Delivers:** a dynamic per-template JSON schema builder (from live `Question` rows, not hand-
authored per template); an optional free-text box at the bottom of each guided template ("Anything
else you'd like to tell us about this person?"); confirms through the same orchestration service,
scoped so it can never create a family member or relationship.
**Demoable at completion:** typing a fact into one template's narrative box updates only that
subject's own answers, with an out-of-scope fact (naming a different person) surfaced for
clarification rather than silently misapplied.
**Maps to:** Plan Task 13.

### Milestone 2.8 — Full integration walkthrough (Size: S)
**Depends on:** everything above.
**Delivers:** nothing new — a live, scripted walkthrough proving the whole Phase 2 flow end-to-end,
including voice capture, whisper.cpp/Ollama-unreachable degradation, per-item confirmation retry,
the per-template narrative box, the remaining-items summary, and per-person completion indicators.
**Demoable at completion:** Phase 2 considered done.
**Maps to:** Plan Task 14.

### Suggested sequencing
- **Parallelizable now:** 2.1, 2.3, 2.4, and 2.4a have no dependency on each other and can start
  simultaneously if staffed.
- **2.4 and 2.5 are the critical path** — 2.4 is the largest, least-certain milestone (prompt/schema
  iteration); 2.5 is the largest purely-engineering milestone (dependency-ordered orchestration) and
  gates 2.6, 2.7, and the final walkthrough. Start both early even if 2.1-2.3 aren't done yet.
- **Infra prerequisite:** Ollama + `qwen2.5:7b` and a local whisper.cpp instance need to be running
  somewhere reachable from the backend before 2.4/2.4a can be verified past their unit tests (which
  use fake HTTP servers and don't need real instances).

### Open decisions carried into this phase (not yet made — see design doc §6)
- Exact clinical rule for when pregnancy-outcome/assisted-reproduction/gender-transition templates
  are offered (needs a clinical judgment call, not an engineering one).
- Cause of death: plain free-text field vs. routed through `DiseaseCatalog`.
- Confirmed handling for existing `IN_PROGRESS` sessions at ship time (current default: wipe,
  pre-production only).

---

## Phase 3 — Candidate future work (not yet scoped or committed)

These are forward-looking options raised during Phase 2 research, not approved work. Listed here
so they aren't lost, not because they're scheduled.

- **Upgrade extraction model** to Qwen2.5-14B (or a newer generation, e.g. Qwen3) once GPU-backed
  hardware is available — the integration is already built so this is a config change, not a
  rewrite.
- **Fine-tune the local model** on in-domain examples once the team has accumulated a few hundred
  real or synthesized labeled family-narrative extractions — explicitly a phase-two optimization
  per the research, not a Phase 2 launch prerequisite.
- **Production-grade serving** (vLLM, GPU server, monitoring) if/when request volume makes
  single-instance Ollama a bottleneck — see `docs/TECH_STACK.md` for what this would involve.
- **Pilot evaluation harness** — a small held-out set of sample family narratives with known-correct
  extractions, to measure real accuracy rather than relying on general-purpose benchmarks (none of
  which cover this exact task, per the research).
