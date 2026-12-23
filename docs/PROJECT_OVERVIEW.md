# QuestionnairePlatform (QP) — Project Overview

> High-level summary for stakeholders and new team members. For implementation-level detail, see
> the dated spec/plan pairs under `docs/superpowers/specs/` and `docs/superpowers/plans/`.

## What this project is

QP is a genetic-risk-assessment questionnaire platform: a patient describes their family's medical
history, the system builds a structured family tree (pedigree), and that pedigree drives a
clinical risk assessment. The platform has two main parts:

- **Backend** (`QP/`) — Spring Boot 4.1 / Java 21, REST API + PostgreSQL, a JSON-rule-driven
  conditional-logic engine that decides which questions to show based on facts already collected.
- **Frontend** (`patient-portal/`) — React 19, the patient-facing intake and family-member
  management UI, plus a pedigree viewer/editor.

## Current scale (backend)

| | |
|---|---|
| REST endpoints | 37, across 9 controllers |
| Service classes | 10 |
| JPA repositories | 21 |
| Entities | 42 |
| DTOs | 31 |
| Structured clinical answer types | 7 (disease, genetic findings, twinship, adoption, pregnancy outcome, assisted reproduction, gender transition) |
| Liquibase changesets | 33 |
| Automated tests | 169 (backend) + Vitest/Playwright (frontend) |

## Core architecture pattern

Every question's visibility is controlled by a **JSON rule** (`templateRule` / `visibilityRule`,
JSONB) evaluated at runtime against the subject's own facts (`ruleEngine.evaluate(rule,
subject.facts())`). This means clinical branching logic — "only ask about pregnancy outcome if X"
— changes via **data** (a question's rule, seeded/edited through the admin API), not code.

New clinical facts don't need a new database column either: every answer-writer has a generic
fallback (`mergeIntoAdditionalFacts`) that stores any new fact in a JSONB bucket already present on
`Person`/`FamilyMember`. In practice this means most new question types are a content change, not
a migration.

## Phase 1 — Complete

Delivered the full answers-first intake flow: guided questionnaire → structured clinical data
capture (7 answer types) → pedigree export/viewer (via an integrated third-party rendering
service, PedigreeDraw) → post-completion editing. **313 files changed, ~36,000 lines shipped**, 0
failing tests at hand-off.

**Specs/plans:** `2026-10-24-patient-portal-phase1`, `2026-10-29-auth-removal-and-independent-passes`,
`2026-11-01-structured-pedigree-questions`, `2026-11-02-pedigree-viewer-and-post-completion-editing`.

## Phase 2 — In progress: "Pedigree first, ask questions later"

**Direction (from engineering management):** reverse the current flow. Instead of marching every
patient through the full predefined questionnaire, let them describe their family in free text
first, build the pedigree from that, then ask only the clinically-relevant questions still
missing. Goal: shorter, less repetitive intake for the common case.

**What's unchanged:** the rule engine, the data model, and every existing endpoint. Phase 2 adds a
new entry point onto the same system — it does not replace the gap-detection mechanism, it feeds it
a head start.

**What's new:**
1. A narrative intake screen — the patient types or speaks anything about their family, no
   structure imposed. Voice is transcribed locally via whisper.cpp, never the browser's own
   speech-recognition API (which defaults to cloud transcription on most browsers).
2. **AI extraction** turns that narrative into a reviewable draft matching the system's existing
   data contracts (relationships, vital status, the 7 structured answer types) — never persisted
   directly; the patient must review and confirm before anything is saved.
3. A single **backend confirmation-orchestration endpoint** (`NarrativeConfirmationService`)
   persists a confirmed draft — not the frontend calling individual endpoints itself — because
   creating family members in the right dependency order and avoiding duplicate relationship rows
   (some relationship types are auto-linked internally by the existing `FamilyMemberService`,
   others need an explicit follow-up call) is backend logic, not something safe to re-derive in the
   UI. Failures are per-item and retryable.
4. Tree-building (who's in the family, relationship, vital status) is front-loaded ahead of
   medical-history content.
5. A new **"remaining items"** summary shows exactly what clinically-relevant information is still
   missing, replacing "fill out every template regardless," alongside a per-person completion
   percentage.
6. An optional **per-template free-text box** lets a patient add narrative detail about one person
   without leaving the guided questionnaire — the same extraction/confirmation infrastructure,
   scoped to just that person and template.

### The AI architecture decision

The free-text requirement came with a non-negotiable constraint: patient narrative (sensitive
health/genetic information) must never be exposed to a third-party LLM API. A dedicated research
pass compared cloud LLM APIs (Azure OpenAI, AWS Bedrock, Google Gemini, Anthropic), classical NLP
libraries, clinical-domain NLP toolkits, and locally-hosted open-weight LLMs against this
requirement. Conclusion: **no cloud LLM vendor can satisfy a literal no-external-exposure
requirement**, since all of them necessarily process plaintext on vendor-controlled infrastructure
during inference — compliance guarantees (BAAs, no-training-on-data) address legal/storage risk,
not the existence of third-party processing itself. Classical and clinical NLP tools, meanwhile,
have no built-in capability to extract family-relationship structure at all.

**Final decision: a locally-hosted, open-weight LLM — Qwen2.5-7B, served via Ollama — running
entirely on infrastructure this team controls.** Paired with JSON-schema-constrained decoding
(guarantees valid output shape) and a mandatory human review/confirm screen before persistence
(the actual safeguard against incorrect extraction, since schema validity never guarantees factual
correctness). Qwen2.5-14B is the higher-quality alternative, held back only by current hardware
(needs ~16GB RAM/VRAM); the integration is built so upgrading model size later is a config change,
not a code change.

**Full research report:** `reports/Local AI extraction for pedigree data.md`
**Design + plan:** `docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md`,
`docs/superpowers/plans/2026-11-12-pedigree-first-intake.md`

### Status

Architecture fully finalized, including a mentor design review that closed three remaining gaps:
voice input (local whisper.cpp) is in scope, draft persistence is a single backend orchestration
endpoint rather than frontend-driven calls, and an optional per-template narrative box is part of
this phase. Design doc and implementation plan are up to date with every decision. Implementation
has not yet started.
