# Pedigree-first intake (Phase 2) — design

## Status
Revised three times. The first draft deliberately scoped out free-text/AI extraction as a non-goal,
reasoning that a guided family-tree-builder UI alone would hit the "easier, shorter" goal without
the risk of a new AI dependency. The user overrode that call directly: the patient must be able to
type anything about their family, completely unconstrained, and AI extraction is required to turn
that into structured data before the existing gap-detection narrows down what's left to ask. That
produced a second decision — **Google Gemini** as the AI provider — which the user then reversed
once the actual requirement surfaced: patient narrative (potentially sensitive health/genetic
information) must never be exposed to an external/third-party LLM API, full stop. A dedicated
research pass (`reports/Local AI extraction for pedigree data.md`) confirmed no cloud LLM vendor —
Gemini included, regardless of enterprise/BAA tier — can satisfy a literal no-external-exposure
requirement, since all of them necessarily process plaintext on vendor-controlled infrastructure
during inference.

A third revision, driven by an architectural design review (mentor comments) and consolidated into
an external high-level document ("Questionnaire Platform (QP v2) — High-Level Architecture &
Functional Flow", the authoritative latest synthesis of every decision below), closed three gaps
the original 2026-11-12 draft left open: (1) voice input is now **in scope** for this phase, not
deferred — transcribed locally via whisper.cpp, never a cloud speech API; (2) persistence of a
confirmed draft is a **single backend orchestration endpoint** (`NarrativeConfirmationService`),
not the frontend walking individual endpoints itself, with an explicit per-item retry design; (3)
an **optional per-template free-text box** lets a patient add narrative detail for one person
without reopening the whole-family narrative flow. The following decisions are now final:

- **AI provider: a locally-hosted, open-weight LLM — Qwen2.5-7B, served via Ollama.** Runs entirely
  on infrastructure this team controls; nothing about the patient narrative is ever sent to a
  third party. This replaces the earlier Gemini decision outright, not alongside it. (Qwen2.5-14B
  was evaluated as a higher-quality alternative but needs ~16GB VRAM/RAM headroom this team's
  current hardware doesn't have; the integration is written against Ollama's model-name config so
  upgrading to 14B — or to a newer generation such as Qwen3 — later is a config change, not a code
  change.)
- **A review/confirm step is required** before anything the AI extracted is actually persisted —
  the user's own call, explicitly for the reason this document already anticipated: a silent wrong
  extraction on clinical/genetic data is a correctness risk, not a UX nicety. This matters even more
  now: the research found the closest published analogue (clinical family-history extraction) tops
  out around two-thirds F1 even with state-of-the-art models, so this feature is designed from the
  outset around human review, not full automation.
- **Voice input is in scope, transcribed locally.** The patient may type or record; a locally-hosted
  Whisper model served through whisper.cpp converts speech to text before it ever reaches the
  extraction step. The browser's own speech-recognition API is explicitly not used (§7.1) — it
  defaults to cloud transcription in most browsers, which would violate the same no-external-
  exposure requirement that reversed the Gemini decision.
- **Persistence of a confirmed draft goes through one backend orchestration endpoint**
  (`POST /{sessionId}/narrative-confirm`, §7.2), not a sequence of calls the frontend drives itself.
  The orchestrator reuses the existing per-method-transactional services directly (in-process Java
  calls), tolerates partial failure per item, and returns a structured per-item result the patient
  can use to retry only what failed.

Everything below section 7.4 (vital status facts, the rule-engine gating, the `remaining-items`
endpoint) is unchanged and still required — the AI piece is a new front door onto the same data,
not a replacement for the gap-detection mechanism already designed. Grounded in the real engine
code (`AssessmentService`, `Template`/`Question`/`SubjectScope` entities, `FamilyMember`/`Person`
columns, every `AnswerWriter`, and — newly, for this revision — `FamilyMemberService.create()`'s
internal relationship auto-linking), not the schema docs alone.

## 1. Intent and why

Today every patient (and every family member whose pass they fill in) marches through the full,
static, admin-authored list of workflows/templates, in a fixed order, regardless of whether any
given template actually applies to them. A handful of templates already carry a `templateRule`
(`Template.templateRule`, evaluated by `ruleEngine.evaluate(rule, subject.facts())` in
`resolveNextApplicableTemplate`) or a per-question `visibilityRule`, but this is the exception, not
the default — most of the length and repetition patients feel (a 70-year-old grandfather still
being asked about pregnancy outcome, a family member with no reported disease still being asked for
genetic findings) comes from templates that *could* be conditional but aren't yet.

The manager's original ask was "easier, not lengthy" — the user's follow-up direction is more
specific and stronger than that alone requires: the patient should be able to say anything about
their family, in their own words (typed or spoken), with no form fields constraining them, and the
system should extract whatever it can, then ask only for what's genuinely still missing. That's a
real requirement now, not an implementation detail left to the builder.

This still doesn't require changing *what* is stored or *how* it's stored. The data model
(`Person`, `FamilyMember`, relationships, `Disease`, etc.) has never been ordered by question
order; `PedigreeExportService` already assembles a valid pedigree from whatever's in the DB at any
point mid-assessment (confirmed by the pedigree-viewer work's "sparse pedigree" decision); every
`AnswerWriter` already has a fixed, well-defined JSON contract per concept (disease, twinship,
adoption, etc. — see the 2026-11-01 structured-pedigree-questions design, §5). What changes is
*how data gets into that model*: alongside the guided, click-through UI (`FamilyMemberHub`, the
`STRUCTURED` question forms), a free-text (or spoken) narrative is now a second front door onto the
exact same contracts, and — new in this revision — so is a small, per-template free-text box for
adding detail about one person without leaving the guided flow. The AI's job is narrow and specific
— turn prose into JSON matching contracts this system already enforces and already trusts — not to
invent new behavior, new question types, or a new persistence path. Everything the AI produces is a
**draft**: nothing is written to the database until the patient reviews it and the (possibly
corrected) draft is submitted to the new backend confirmation endpoint, which itself only ever
calls the same services a manual, click-through patient already drives today. The AI never gets its
own write path to the database.

Once that narrative (confirmed or partial) is in, the reversal this phase needs is almost entirely
in *when* clinical detail gets asked relative to *when* the tree exists, plus using the facts the
tree now provides to cut the remaining clinical-detail list down to only what's missing — this was
already designed (§7.4-§7.8) before the AI requirement was added, and none of it changes: the
`remaining-items` gap detector doesn't care whether a fact came from a spoken narrative, a typed
narrative, a per-template free-text box, or a clicked form, it just reads whatever's in the
database.

## 2. What exists today (recon findings, not assumptions)

- `Template.subjectScope` (`PROBAND_ONLY`/`FAMILY_MEMBER_ONLY`/`BOTH`) and `Template.displayOrder`
  within a `Workflow` (itself ordered by `Workflow.displayOrder`) already fully determine the walk
  order — reordering is a data change (reseed), not a code change.
- `Template.templateRule` / `Question.visibilityRule` are JSONB, evaluated against
  `Subject.facts()` via an injected `ruleEngine` — a real, already-shipped conditional-inclusion
  mechanism, just lightly used today.
- `AssessmentService.resolveSubject()` builds `facts()` via `personFactsMapper.toFacts(person)` /
  `familyMemberFactsMapper.toFacts(familyMember)` — i.e., facts are derived from the subject's own
  entity columns, not from arbitrary prior answers. `FamilyMember`/`Person` already have `deceased`
  (Boolean) and `deceasedDateTime` columns, already exposed by both mappers (confirmed).
- `FAMILY_MEMBER_HUB` is a zero-question "waypoint" template, always reachable, used to add family
  members mid-walk today (interleaved with other templates, not front-loaded).
- `FamilyMemberController`/`PartnerRelationshipController`/`ParentChildRelationshipController` have
  full create + PATCH — relationship data can already be entered and *corrected* without the
  question engine at all, exactly the shape a tree-first step needs.
- **`FamilyMemberService.create()` already auto-creates the underlying relationship row for most
  relationship types** (new recon finding, this revision). `FamilyMemberCreateRequest` carries a
  `relationshipType` and a `scopeId` (the proband by default, or another already-created family
  member); its private `autoCreateGraphEdges(...)` auto-creates the matching `ParentChildRelationship`
  or `PartnerRelationship` row (including auto-attaching a second parent when one is already on
  record) for relationship types in `CHILD_OF_SCOPE_TYPES`, `PARENT_OF_SCOPE_TYPES`, and `SPOUSE`.
  Only relationship types outside that set — siblings, grandparents, aunts/uncles, cousins,
  nieces/nephews — need an explicit follow-up call to `ParentChildRelationshipService`/
  `PartnerRelationshipService`. Calling those services again for an already-auto-linked type creates
  a **duplicate** relationship row. This is load-bearing for §7.2's confirmation-orchestration
  design and was not known at the time of the original draft.
- `FamilyMemberService.create()` throws `DuplicateResourceException` if a second family member with
  a *singular* relationship type (e.g. a second "MOTHER") is added under the same scope — a
  realistic AI-extraction failure mode, not a system bug, and needs explicit per-item handling in
  the confirmation orchestrator (§7.2).
- The seven `STRUCTURED` questions (disease, genetic findings, twinship, adoption, pregnancy
  outcome, assisted reproduction, gender transition — 2026-11-01 design) are the only place
  "clinical detail that references another family member" is asked; none of them are required
  (`validation: null`, by design) — so none of them currently block completion, they're just always
  *shown*, even when nearly always "not applicable."
- `PedigreeExportService.export()` and `PedigreeDiagramService`'s render-on-demand already work
  against whatever data exists right now — nothing here needs them to change.
- All relevant write-side services (`AssessmentService`, `FamilyMemberService`,
  `ParentChildRelationshipService`, `PartnerRelationshipService`) are class-level
  `@Transactional(readOnly = true)` with each mutating method individually `@Transactional` — i.e.,
  every existing create/mutate call is already its own small, atomic, independently-committing
  transaction. This is exactly the property §7.2's non-transactional orchestrator design depends on.

## 3. Goals

- A patient can describe their family in their own words — typed or spoken — with no fields or
  format constraining them, and have the system extract family members, relationships, vital
  status, and clinical history from it wherever it reasonably can.
- Nothing the AI extracts is persisted silently — the patient always sees a plain-language draft of
  what was understood and can correct or remove anything before it becomes real data.
- Whatever the narrative didn't cover (or covered ambiguously) becomes a gap exactly like any other
  missing fact — `remaining-items` (§7.8) doesn't distinguish "came from AI" vs "came from the
  manual form," so the patient is asked only for what's still actually missing, through the same
  existing structured questions, once the narrative is confirmed.
- The guided manual UI (`FamilyMemberHub`, the click-through `STRUCTURED` forms) keeps working
  exactly as designed in §7.4-§7.8, unconditionally — the narrative is an additional, faster front
  door onto the same data, not a replacement a patient is forced to use.
- A patient can also add narrative detail about one person, in context, from inside any template,
  without leaving the guided flow (§7.7) — this is additive to the whole-family narrative, not a
  replacement for it.
- Noticeably fewer screens for the common case — the actual, qualitative success measure the
  manager cares about, now reachable several ways (speak it, type it, add detail inline, or the
  already-designed guided/conditional flow) instead of one.
- Zero change to pedigree-export correctness: the same entities, same `AnswerWriter`s, same export
  schema back every path, regardless of which front door populated them.

## 4. Non-goals

- A multi-turn conversational chat interface. The whole-family narrative intake is one submission
  (the patient can submit more narrative later if they remember something, which simply runs
  extraction again against the same session) reviewed once, not a back-and-forth dialogue with the
  AI — this keeps the surface small and keeps "what got persisted" always traceable to one clear
  review step, not an open-ended conversation history to audit.
- The AI gaining its own path to write to the database. It only ever produces a draft; persistence
  happens exclusively through the new backend orchestration endpoint (§7.2), which itself only ever
  calls the same services a manual patient already uses.
- No change to `AnswerWriter`s, the pedigree-export JSON shape, or the PedigreeDraw integration.
- No change to how admins author workflows/templates/questions (same admin CRUD, same `STRUCTURED`
  mechanism) — only *what* gets authored (more conditional rules, reordered content) and a handful
  of new facts inputs.
- No rework of the per-subject "pass" / switch-into-family-member model — still used, just reached
  differently (§5.3) or bulk-populated (§7.1/§7.2) before it's ever walked.
- Not reopening `CANCER_RISK_PROFILE` scope, the >4-disease catalog rule, or any other item already
  on record as "pending mentor"/"out of scope" from earlier design docs.
- Cloud or browser-default speech recognition. Voice is in scope (§3), but only via locally-hosted
  whisper.cpp — the browser's built-in `SpeechRecognition`/Web Speech API is explicitly rejected
  (§7.1) because its default behavior sends audio to a cloud vendor.

## 5. Anti-goals (would mean this went wrong even if it "works")

- **A wrong AI extraction getting persisted without the patient seeing it.** This is the single
  most important anti-goal added by this revision: clinical/genetic data drives an actual risk
  assessment, so a misattributed disease, wrong relationship, or hallucinated detail silently
  entering the pedigree would be a real correctness failure, not a rough edge. The review/confirm
  step (§7.0) exists specifically to prevent this and must never be bypassable.
- **A malformed or incomplete model response crashing the flow** instead of degrading to "here's
  what I could understand, please fill in the rest yourself" — an unreachable Ollama/whisper.cpp
  instance, a timeout, or a response that doesn't match the expected shape must land the patient
  back on the ordinary guided UI, not a dead end.
- **Trusting the model's output as factually correct just because it parsed.** Schema-constrained
  decoding (Ollama's `format`) only guarantees the response is valid JSON matching the shape — it
  guarantees nothing about whether the values are right. A confidently-wrong extraction that happens
  to be well-formed JSON is exactly as dangerous as a malformed one; the review/confirm step (§7.0)
  is the actual safeguard, not schema validity.
- **Creating a duplicate relationship row by re-deriving what `FamilyMemberService.create()` already
  auto-linked** (new this revision — see §2's recon finding). The confirmation orchestrator must
  call `ParentChildRelationshipService`/`PartnerRelationshipService` only for relationship types
  outside the auto-linked set; doing otherwise is a real, silent data-correctness bug, not a
  theoretical risk.
- **Attempting to create a relationship or answer that depends on a family member whose own
  creation failed**, instead of recognizing the dependency and skipping those items with a clear
  reason — a drafted person's `scopeId` can point at another drafted (not-yet-persisted) person, so
  dependency order and failure propagation are load-bearing, not incidental.
- The tree-building step itself becoming a long form before any payoff — it must stay to "who,
  relationship, sex, age, alive/dead" and defer everything else, or it just relocates the length
  problem instead of removing it.
- Inventing a new cross-subject gate to force this ordering (see §7.4's resolution of this) — the
  per-subject pass model is explicitly subject-independent today (confirmed in
  `AssessmentService`'s own comments: every subject owns its own position, there is no single
  active subject), and reworking that is an explicit non-goal (§4). The front-loading this design
  wants has to be achieved by reordering + UX nudging, not by bolting on new shared state.
- A question the new rules should have hidden still appearing (stale facts, a rule referencing a
  fact that was never populated) — worse than today's "always ask," because it would look broken
  rather than merely thorough.
- Breaking any session already `IN_PROGRESS` under the old ordering when this ships (§6, open item).

## 6. Constraints / what's left open (genuinely not mine to decide)

- **Patient narrative text (and audio) never leaves this system.** Audio is sent only to a
  locally-hosted whisper.cpp instance; the resulting text (or directly-typed text) is sent only to a
  locally-hosted Ollama instance (running Qwen2.5-7B) — both on infrastructure this team controls,
  no third-party API call is made at all. This is the explicit, informed reversal of the earlier
  Gemini decision (§Status) — documented here as the real architectural constraint now in force, not
  re-litigated. No other patient data (session id, prior answers) is sent alongside the narrative
  unless a future revision decides it's needed for better disambiguation — this version sends only
  the free text itself to the extraction model.
- **whisper.cpp and Ollama must be deployed so that nothing involving raw audio or narrative text
  crosses onto infrastructure this organization doesn't control** — in practice, the same host (or
  the same fully-private network segment with no public egress) as the Spring Boot backend,
  PostgreSQL, and PedigreeDraw. Where exactly that infrastructure runs is a deployment decision, not
  this design's to make (see below) — this constraint only fixes the *boundary*, not the box.
- A new config section is needed (model name, base URL, timeout — no API key, since both whisper.cpp
  and Ollama run unauthenticated on infrastructure this team already controls) the same way
  `pedigree.render.service.*` already exists — exact key names are implementation detail (§8), not
  a product decision.
- **Where whisper.cpp/Ollama themselves run is an infra/deployment decision, not this design's to
  make** — a dedicated server/workstation reachable from the QP backend, sized for at least a
  7B-class model (research: ~5-8GB RAM/VRAM at Q4 quantization) plus whisper.cpp's own (much
  smaller) footprint. This design only assumes HTTP endpoints exist; provisioning them is out of
  scope here.

These need the user's or a clinical mentor's call before implementation — flagged, not guessed:

1. **Which templates become conditional on which fact, exactly.** This design names the obvious
   cases (cause-of-death on deceased, pregnancy-outcome/assisted-reproduction/gender-transition on
   an explicit opt-in flag collected during tree-building) but the precise clinical rule for, e.g.,
   when pregnancy-outcome is even offered as an option, is a clinical judgment call, not an
   engineering one — same category as the already-standing `CANCER_RISK_PROFILE` deferral.
2. ~~Whether `deceased`/vital-status fields are already in `familyMemberFactsMapper`'s output.~~
   **Resolved during builder-check:** both `PersonFactsMapper` and `FamilyMemberFactsMapper` already
   expose `deceased`/`deceasedDateTime`. §7.6's "expand facts" work is therefore smaller than
   originally scoped — it only needs to add the two new flags from §7.7, not `deceased` itself.
3. **Existing `IN_PROGRESS` sessions when this ships.** Reordering workflows/templates changes what
   `resolveNextApplicableTemplate` sees mid-walk. Given this is pre-production (dev/test data only,
   confirmed by this session's own test runs), the likely answer is "wipe test sessions, no
   migration needed" — but that's a call for whoever ships this, not assumed here.
4. **Cause of death: free-text field on `FamilyMember`, or routed through `DiseaseCatalog`.** This
   design defaults to a plain free-text column (simplest, no new coupling to the disease engine)
   — flagged for confirmation since a cause of death is sometimes itself a reportable disease.

## 7. The parts of the how, decided

### 7.0 Narrative intake — capture, extract, review

A new screen, reachable as the first thing a patient sees (alongside, not instead of, the existing
"add a family member" hub): a single open text area — "Tell us about your family, in your own
words" — plus a microphone control, with no structure imposed on what the patient types or says.

**Capture (frontend):** the browser's `MediaRecorder` API captures audio when the patient records;
it only records, it performs no speech recognition itself (§7.1 explains why this distinction
matters). Typed input skips straight to extraction.

**Backend — extraction only, never persistence:**

- New `FamilyNarrativeExtractionService`, following the exact same integration shape this codebase
  already established for PedigreeDraw (`PedigreeDiagramService`, 2026-11-02 design): a plain
  `java.net.http.HttpClient` call, no new SDK dependency, configured base URL/model via
  `application.yml` (new `ai.extraction.ollama.*` keys, same pattern as
  `pedigree.render.service.*`) — no API key, since this calls a locally-hosted Ollama instance on
  infrastructure the team controls, not a third-party service.
- Calls Ollama's `/api/generate` endpoint (`POST {base-url}/api/generate`) with `"model":
  "qwen2.5:7b"`, `"stream": false`, and a `"format"` field holding an explicit JSON schema
  (Ollama's grammar-constrained structured-output mode, lowering to GBNF under the hood) — the
  schema is built directly from the contracts this system already has: `FamilyMemberCreateRequest`
  shape (relationshipType, maternalPaternalSide) per mentioned relative, vital status
  (`deceased`/`deceased_date_time`/`cause_of_death`, from §7.5), and, where the narrative mentions
  them, the same `DiseaseEntry`/`MutationEntry`/etc. shapes already defined field-by-field in the
  2026-11-01 structured-pedigree-questions design §5 — not a new shape invented for this feature.
  Asking the model to conform to a schema that already exists elsewhere in this codebase is what
  keeps the AI's job narrow: translation, not design.
- Returns a **draft**, not a write — every extracted person/fact, plus anything the model flagged as
  mentioned but ambiguous or unmapped (e.g. "my brother" when the narrative never distinguishes
  which of two already-mentioned brothers it means) surfaces as an `unmatchedFragment` for the
  patient to resolve manually, rather than the service guessing. Per the research, schema-constrained
  decoding only guarantees the JSON *shape* is valid — it does nothing to stop the model confidently
  guessing a wrong answer to an ambiguous reference — so the prompt must explicitly instruct the
  model to emit an `unmatchedFragment` rather than resolve anything it isn't certain of, and this is
  treated as the primary safeguard, not a nice-to-have.
- Degrades to an empty-ish draft (not an error page) on any extraction failure (Ollama unreachable,
  timeout, malformed JSON, non-2xx) — same error-translation discipline already established for
  PedigreeDraw (§5): the patient always lands somewhere usable, at worst "nothing extracted, use
  the guided form instead."

**Frontend — review before anything is real:**

- A new review screen renders the draft in plain language, grouped per extracted family member
  ("Mother — Jane — alive" / "Father — deceased, cause: heart attack" / "Disease reported for
  Mother: breast cancer, diagnosed around 45"), each item editable or removable, plus a visible list
  of `unmatchedFragments` the patient can either manually resolve (by editing an item to supply the
  missing detail) or discard.
- Only on explicit confirm does the frontend send the (possibly edited) draft to the single backend
  confirmation endpoint (§7.2) — nothing is persisted before that click.

### 7.1 Voice capture: local whisper.cpp, never the browser's own speech recognition

The browser's built-in Web Speech API (`SpeechRecognition`) is explicitly **not** used for voice
input, even though it is the path of least implementation effort. Its default behavior in most
browsers (e.g. Chrome) sends recorded audio to a cloud vendor for transcription — exactly the kind
of third-party exposure that reversed the Gemini decision. An on-device opt-in exists on some
browsers but is inconsistent and not independently auditable by this team.

Instead:

- The frontend uses `MediaRecorder` purely to capture an audio blob — no transcription happens in
  the browser.
- New `SpeechToTextService` (backend) forwards that audio to a locally-hosted whisper.cpp instance
  over HTTP (`ai.transcription.whisper.*` config, same no-API-key pattern as Ollama) and returns the
  transcript.
- Proposed API: `POST /api/v1/assessment/{sessionId}/transcribe`, audio in, transcript text out. The
  patient can edit the transcript before it's sent to extraction (§7.0) — transcription errors are
  corrected the same way a typo in typed text would be.
- Same degrade-gracefully discipline as Ollama (§7.0, §5): if whisper.cpp is unreachable or times
  out, the patient falls back to typed input, never a dead end.
- Temporary audio is deleted after transcription per the approved retention policy; raw audio,
  transcripts, and narrative text are excluded from application logs.

### 7.2 Backend confirmation orchestration: one endpoint, dependency order, per-item retry

This supersedes the original draft's assumption that the frontend would walk the confirmed draft
and call `POST /family-members`/`POST /answer`/relationship-CRUD directly, in order. That approach
cannot correctly handle the relationship auto-linking behavior found during this revision's recon
(§2) without duplicating orchestration logic in the frontend; it belongs in the backend.

- New `NarrativeConfirmationService`, exposed as `POST /{sessionId}/narrative-confirm`. The frontend
  sends the full (possibly edited) draft once; the backend does all the sequencing.
- **Dependency order, not an arbitrary loop.** Each drafted family member's `scopeId` may reference
  another drafted family member who has not yet been persisted. The orchestrator creates drafted
  family members in dependency order: a person used as another drafted person's scope must be
  created, and its real persisted UUID resolved, before the dependent item is submitted. A stable
  `itemRef` per draft item (assigned by the frontend when the draft is built, echoed back by the
  backend) is the mechanism for this same-request reference resolution — not only for retries.
- **Respect the auto-linking behavior (§2).** For relationship types `FamilyMemberService.create()`
  already auto-links (parent, child, spouse — see §2's recon finding), the orchestrator calls only
  `FamilyMemberService.create()` with the resolved `scopeId`; it must **not** also call
  `ParentChildRelationshipService`/`PartnerRelationshipService` for that same relationship, or a
  duplicate row results (§5 anti-goal). For relationship types outside that set (siblings,
  grandparents, aunts/uncles, cousins, nieces/nephews), the orchestrator calls the explicit
  relationship service after both endpoints of the relationship are resolved to real UUIDs.
- **Non-transactional orchestrator, individually-transactional operations.** Every existing write
  method this orchestrator calls (`FamilyMemberService.create`, `ParentChildRelationshipService.create`,
  `PartnerRelationshipService.create`, `AssessmentService.submitAnswer`) is already its own
  `@Transactional` method (§2). `NarrativeConfirmationService` itself must **not** be wrapped in an
  outer `@Transactional` — doing so would make a later item's failure roll back earlier successful
  items via Spring's default propagation, defeating the partial-progress tolerance this design
  requires. Each inner call keeps its own independent transaction only when the orchestrator itself
  has no surrounding transaction.
- **Per-item outcome, never an all-or-nothing result.** The orchestrator catches a failure per item
  (including the expected `DuplicateResourceException` case from §2 — a realistic AI-extraction
  mistake, not a system bug), records `{itemRef, status: SUCCESS|FAILED, createdId, reason}`, and
  continues with the remaining independent items. An item that depends on a family member whose own
  creation failed is skipped and recorded as failed (reason: dependency failed), never attempted
  with a missing or stale reference.
- **Retry is the same endpoint, a smaller request.** The frontend resubmits only the failed subset
  (by `itemRef`); since a failed item was never persisted (its own transaction rolled back), retrying
  is safe without an idempotency key — nothing exists yet to duplicate.
- No separate AI database is introduced. Confirmed information lands in exactly the same tables a
  manual, click-through patient already writes to: `PERSON`, `FAMILY_MEMBER`, the relationship
  tables, `QUESTION_RESPONSE`, and the applicable structured clinical-information tables.

### 7.3 Patient review and confirm, unchanged in substance

The patient can edit or remove people, correct relationships and medical facts, add missing
details, and resolve ambiguity before confirming — exactly as originally designed. All edits update
the in-memory draft only. The only change from the original draft is *what* happens on confirm
(§7.2, a single backend call) rather than *whether* confirm is required (unchanged: it always is).

### 7.4 Tree-building becomes workflow #1, not an interleaved step — enforced for the proband's
own walk, encouraged (not hard-gated) across family members

Reorder `workflow.display_order` (reseed, not code) so family-tree-building runs first for the
**proband's own sequence**: `FAMILY_MEMBER_HUB` (add every family member you know about), then
each added member's existing demographics template (§7.5), then medical-history workflows. This is
real and enforceable with zero new mechanism, because it only touches the proband's own
`applicableTemplatesInOrder` — the same ordering lever `resolveNextApplicableTemplate` already
uses.

What this design does **not** do (per the anti-goal in §5): hard-block the proband from reaching
medical-history content until every family member's own demographics pass is separately complete.
`AssessmentService` keeps every subject's position independent by design (confirmed in its own
comments), and forcing a cross-subject "is the whole tree done" gate would be new shared state this
design explicitly avoids inventing. Instead, front-loading for family members is achieved by UX,
not a gate: the new remaining-items summary (§7.8) surfaces "Dad — demographics not started" right
alongside clinical gaps, so an incomplete tree stays visible and one click away, without a hard
block. If product experience later shows this isn't enough encouragement, a real gate is a
follow-up, not part of this phase.

### 7.5 Demographics already exist as a per-subject template — reorder and keep it, don't duplicate
it into the hub form

Recon correction: `FamilyMemberHub.jsx`'s add-member form captures only `relationshipType` /
`maternalPaternalSide` / `scopeId` today — sex, age, and DOB are *not* hub fields, they're answered
through each family member's own `SubjectScope.BOTH` demographics template (`PERSONAL_DETAILS`-
style), reached via "Continue as X" after adding them. This design keeps that mechanism exactly as
it is — sex/age/DOB stay in that existing template, not duplicated onto the hub form — and simply
relies on §7.4's reordering to make that template the first thing reached in each subject's own
walk (proband's own demographics template already sits early; a newly-added family member's own
first applicable template becomes their demographics template once workflows are reseeded).

Vital status needs no new column or hub-form field at all — correction found while grounding the
plan against the real writer code. `PersonAnswerWriter.apply`/`FamilyMemberAnswerWriter.apply`
already map `answer_key = "deceased"` straight onto the existing `deceased` column and
`"deceased_date_time"` onto `deceasedDateTime` (`case "deceased" -> ...setDeceased(...)`, `case
"deceased_date_time" -> ...setDeceasedDateTime(...)`) — both writers' generic `default ->
mergeIntoAdditionalFacts(...)` branch already handles any other answer_key, including a plain
`cause_of_death` key with no fixed column, by merging it into `additionalFacts` (the exact bucket
`facts()` already reads back, per §2). So vital status is three ordinary seeded questions —
`deceased` (RADIO, Yes/No), `deceased_date_time` (DATE, `visibilityRule` on `deceased == true`),
`cause_of_death` (TEXT, same `visibilityRule`) — placed in each subject's own first/demographics
template (§7.5), answered through the existing `/answer` endpoint exactly like every other
question. Zero new migration, zero new DTO field, zero new hub-form field.

### 7.6 Facts already carry vital status; two more flags join them

`deceased`/`deceasedDateTime` are already exposed by both `PersonFactsMapper` and
`FamilyMemberFactsMapper` (confirmed during builder-check) — §7.7's two new boolean flags
(`genderTransitionRelevant`, `assistedReproductionRelevant`) are the only actual additions needed
here. No new mechanism either way — this is the existing `facts()` → `ruleEngine.evaluate(rule,
facts)` path, just with two more keys available to rule authors.

### 7.7 Conditional opt-in flags collected at tree-building time, not asked as full templates later

Two small additive fields, collected inline while adding a person/relationship (same place
`relationshipType` is picked today), each becoming a fact:
Neither of these needs a new column either, for the same reason as §7.5's `cause_of_death`: both
are plain seeded RADIO (Yes/No) questions with an answer_key that has no fixed column, so the
generic `mergeIntoAdditionalFacts` branch writes them straight into the answering subject's own
`additionalFacts` — which `facts()` already merges in wholesale (§2).

- `gender_transition_relevant` — "anything else relevant about gender identity?" — asked as part of
  the subject's own demographics template (§7.5), default unanswered (treated as not relevant).
- `assisted_reproduction_relevant` — "were you/was this family member conceived via assisted
  reproduction or surrogacy?" — likewise asked as part of **the child's own** demographics template,
  not the parent's and not stored on the relationship. This is the corrected placement from
  builder-check: `facts()` is built entirely from the subject's own `Person`/`FamilyMember` row
  (`personFactsMapper`/`familyMemberFactsMapper`, confirmed by reading both — neither joins across
  relationship tables), so the fact has to live on the child's own answered-facts, which asking it
  during the child's own pass already guarantees, with no relationship-table change at all.

With these as facts, `GENDER_TRANSITION` and `ASSISTED_REPRODUCTION`'s `Question.visibilityRule`
(both are `STRUCTURED` questions today, not gated by `templateRule`) flips from "always shown,
usually blank" to "shown only when flagged" — pure reseed, no new column, no new rule-engine
capability.

### 7.8 A new "remaining items" summary, with per-person completion — the one genuinely new
backend/frontend piece reused by every intake path

Once the tree exists, the patient shouldn't have to re-walk every person's full pass to find out
what's left. New `GET /api/v1/assessment/{sessionId}/remaining-items`:

- For the proband and every family member, runs the same applicability + completeness check
  `nextTemplate`/`validateTemplateCompletion` already do per-subject (`applicableTemplatesInOrder`
  filtered by that subject's own facts, each template's required-and-visible questions checked for
  an existing answer) — reused, not reimplemented.
- **Why a full stateless scan, not the existing forward-navigation method.**
  `applicableTemplatesInOrder(forFamilyMember)` filters templates by `SubjectScope` only — it does
  not evaluate `templateRule`. `resolveNextApplicableTemplate(current, forFamilyMember, facts)`
  evaluates `templateRule` but only while moving forward from the current template's position — it
  is built for sequential navigation, not a complete gap audit, and reusing it here would silently
  miss a template earlier in display order that becomes applicable only after a later answer is
  saved. `remainingItems()` must instead independently re-evaluate every applicable template's
  `templateRule` fresh, every time it's called, against a freshly-resolved `Subject` (via
  `resolveSubject`, which already merges current `additionalFacts`) — this is what makes cascading
  applicability (answering one question making an earlier template newly relevant) work for free,
  with no dependency graph, as long as nothing is cached.
- Returns, per subject: name/label, the list of templates still incomplete for them (code + name),
  so the frontend can render "Dad — cause of death, disease history" / "You — disease history,
  genetic findings" with a direct link into each gap, **and** a completion indicator:
  `Completion % = (answered applicable mandatory questions / total applicable mandatory questions) ×
  100`, with the raw answered/total counts shown alongside the percentage. Optional unanswered
  questions are tracked separately and never reduce this percentage. If a subject has no applicable
  mandatory questions at all, the response says so explicitly (no percentage computed) rather than
  dividing by zero.
- Recalculated fresh on every call — after narrative confirmation and after every answer submission,
  whether that answer came from the guided form, the whole-family narrative, or a per-template
  narrative box (§7.9). The frontend must re-fetch rather than hold a stale client-side copy as the
  source of truth.
- Frontend: a new summary screen (reachable after the tree-building workflow completes) replacing
  today's experience of marching through every workflow for every person in turn, plus a visible
  per-person completion badge wherever family members are listed. Clicking an item calls the
  existing `resumeAtTemplate` — no new navigation primitive, just a better entry point into the one
  that already exists.

### 7.9 Optional per-template narrative box — add detail about one person without leaving the
guided flow

New in this revision. At the bottom of each template the patient is actively filling in, an
optional free-text box: "Anything else you'd like to tell us about this person?" This is additive
to the whole-family narrative (§7.0), not a replacement — a patient who skipped or already completed
the whole-family narrative can still use this.

- The subject (which person this is about) and the current template's own question set are already
  known from context — unlike the whole-family narrative, there is no entity/relationship ambiguity
  to resolve here, only structured-answer extraction for one known person.
- The same `FamilyNarrativeExtractionService` handles this, but with a JSON schema scoped to just
  this template's own questions (built from `Question.answerKey`/`validation`, not the fixed
  whole-family shape) — a narrower, simpler extraction than §7.0's. Facts that refer to another
  person or fall outside the current template's scope are flagged for clarification, never silently
  assigned to the current subject.
- Extracted answers are shown for review exactly like the whole-family draft; only on confirm are
  they submitted — through the same `NarrativeConfirmationService` (§7.2), restricted to `ANSWER`
  items for the one selected subject. A template-scoped draft must never create a family member or
  relationship.
- Reuses the same local transcription pipeline (§7.1) if voice input is enabled for this box; typed
  text remains available regardless.

### 7.10 What stays exactly as it is

`AnswerWriter`s, `PedigreeExportService`, `PedigreeDiagramService`/PedigreeDraw integration, admin
CRUD for workflows/templates/questions, the `STRUCTURED` question mechanism and its seven existing
field configs, the `FamilyMemberRole`/relationship model, and the per-subject pass-switching
mechanism (`resolveSubject`, `advancePosition`, visited-templates nav) — all reused as-is, just
reached via the new remaining-items list instead of a strict forward march through every workflow
for every person.

## 8. What's left to the builder

- Exact Ollama tag/version to pull (`qwen2.5:7b` to start), the exact `format` JSON schema, and the
  exact prompt wording (including how it's told to emit `unmatchedFragments` for anything ambiguous
  rather than guessing) — this is the highest-judgment implementation work in this phase and
  deserves real iteration against sample narratives before being considered done, not a one-shot
  guess. No benchmark exists for this exact task (ambiguous-pronoun family-narrative extraction), so
  treat the first working version as a pilot to evaluate, not a finished answer.
- Exact whisper.cpp model size/quantization to run locally, and the exact audio format contract
  between the frontend's `MediaRecorder` output and the `/transcribe` endpoint.
- Exact `NarrativeExtractionDraft` JSON shape, the review screen's exact layout/copy, and the exact
  `itemRef` scheme the frontend assigns when building a draft for confirmation (§7.2) — a simple
  per-draft sequential string is sufficient; the only hard requirement is stability across edits and
  across a retry resubmission.
- Exact per-template JSON schema generation approach for §7.9 (built from live `Question` rows at
  request time, not hand-authored per template).
- Disambiguation default when the narrative names a relative with no clear single referent (e.g.
  "my brother" with two already mentioned) — this design's lean is "always surface as an
  `unmatchedFragment`, never silently pick one," per the anti-goal in §5; confirm this reads
  sensibly once real sample narratives are tried.
- This phase turns out to need **no new table column at all** — `deceased`/`deceasedDateTime`
  already exist, and `cause_of_death`/`gender_transition_relevant`/`assisted_reproduction_relevant`
  all land in the existing `additionalFacts` bucket via the generic writer fallback (§7.5/§7.7). The
  only migrations needed are data-seed changesets: reordered `display_order` values, new `question`
  rows, and new/changed `templateRule`/`visibilityRule` JSON on existing rows. Exact changeset
  numbering follows the existing convention (next available id).
- Exact `templateRule`/`visibilityRule` JSON for each newly-conditional template/question —
  mechanical once §6.1's clinical sign-off lands.
- `remaining-items` response shape (exact JSON, including the completion-percentage fields) and the
  new summary screen's layout — implementer's call, follow this codebase's existing DTO/response-
  shape conventions.
- Test coverage: integration tests for `remaining-items` (per-subject aggregation correctness,
  completion-percentage arithmetic including the zero-mandatory-questions case, especially that a
  hidden/not-applicable template never appears as "remaining"), `NarrativeConfirmationService`
  (dependency ordering, auto-link-vs-explicit-relationship correctness, partial-failure handling,
  retry-of-failed-subset), frontend tests for the new vital-status fields on `FamilyMemberHub`, the
  new summary screen, the voice-capture control, and the per-template narrative box.
