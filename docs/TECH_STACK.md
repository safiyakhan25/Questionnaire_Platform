# QuestionnairePlatform — Technical Documentation & Finalized Tech Stack

> What this project runs on, and why. Versions below are read directly from `QP/pom.xml` and
> `patient-portal/package.json` — update this file if either changes.

## Backend

| Layer | Tool | Version | Why |
|---|---|---|---|
| Language | Java | 21 | LTS, required by Spring Boot 4.1's baseline. |
| Framework | Spring Boot | 4.1.0 | Already established; REST (`spring-boot-starter-webmvc`), validation, JPA all first-party. |
| ORM | Spring Data JPA / Hibernate | (Spring Boot-managed) | Standard with Spring Boot; 21 repositories, 42 entities currently. |
| Database | PostgreSQL | 18.4 (dev) | JSONB support is load-bearing — both the rule engine's `templateRule`/`visibilityRule` and the `additionalFacts` extensibility pattern depend on it. |
| Schema migrations | Liquibase (`spring-boot-starter-liquibase`) | — | 33 changesets so far; every schema change is version-controlled, no manual DDL. |
| Conditional logic engine | `json-logic-java` | — | Evaluates JSON-rule expressions (`ruleEngine.evaluate(rule, subject.facts())`) against live subject data — lets question-branching logic change via seeded data, not code. |
| Validation | `spring-boot-starter-validation` (Bean Validation) | — | Request-level validation across all 9 controllers. |
| Boilerplate reduction | Lombok | — | Entity/DTO getters/setters/builders. |
| Build | Maven (`spring-boot-maven-plugin`) | — | Standard. |
| Testing | `@SpringBootTest` / `@Transactional` integration tests | — | **This codebase's only test style** — no unit-test-with-mocks convention exists; don't introduce one. 169 tests currently. |
| External service integration | `java.net.http.HttpClient` (JDK built-in) | — | Used for both the PedigreeDraw integration and the new AI extraction service — deliberately no HTTP client SDK dependency, kept consistent across the codebase. |

## Frontend

| Layer | Tool | Version | Why |
|---|---|---|---|
| Framework | React | 19.3.1 | |
| Routing | react-router-dom | 7.18.4 | |
| Accessible UI primitives | react-aria / react-stately | 3.52.1 / 3.50.0 | Accessibility (keyboard nav, ARIA) handled by the library rather than hand-rolled. |
| Styling | Tailwind CSS | 4.3.3 | Plus `tailwindcss-react-aria-components` to bridge Tailwind utility classes onto React Aria's unstyled components. |
| Build tool | Vite | 6.4.5 | |
| Language | TypeScript | 6.0.3 | Mixed with `.jsx` — not a full TS migration, used where already adopted. |
| Unit testing | Vitest + Testing Library | 4.1.12 | |
| E2E testing | Playwright | 1.64.1 | |
| Linting | oxlint | 1.88.0 | |

## AI extraction stack (finalized — Phase 2)

**Requirement that drove this decision:** patient narrative (sensitive health/genetic data) must
never be exposed to a third-party LLM API. This ruled out every enterprise cloud LLM option (Azure
OpenAI, AWS Bedrock, Google Gemini — including enterprise/BAA tiers — and Anthropic), since all of
them necessarily process plaintext on vendor-controlled infrastructure during inference. Full
comparison: `reports/Local AI extraction for pedigree data.md`.

| Component | Choice | Why |
|---|---|---|
| Model | **Qwen2.5-7B** | Best-evidenced schema-adherence/extraction-accuracy among open models realistically runnable on current hardware (no dedicated GPU, ~16GB system RAM). Qwen2.5-14B scored higher in research but needs ~16GB RAM/VRAM just for weights — held back as a hardware-gated upgrade, not a quality rejection. |
| Serving runtime | **Ollama** | Lowest setup friction of the three realistic options (Ollama / llama.cpp / vLLM); exposes a plain HTTP API; native JSON-schema-constrained (`format`) output, lowering to grammar-constrained decoding under the hood — no separate constrained-decoding library needed. |
| Speech-to-text | **Whisper, served through whisper.cpp** | Voice input is in scope (finalized architecture review): the browser's own speech-recognition API defaults to cloud transcription on most browsers, which would violate the same no-external-exposure requirement that reversed the Gemini decision. whisper.cpp is CPU-friendly and the same tooling family as llama.cpp/Ollama, so it fits the already-established "infrastructure the team controls" pattern with no new operational model. Browser `MediaRecorder` only captures audio — it performs no transcription itself. |
| Confirmation orchestration | **`NarrativeConfirmationService`, backend-driven** | A single `POST /narrative-confirm` endpoint, not the frontend walking individual endpoints — required because `FamilyMemberService.create()` already auto-creates most parent/child/spouse relationship rows internally (confirmed by reading it), so correct persistence needs dependency-ordered creation and auto-link-vs-explicit-relationship awareness the frontend has no way to replicate safely. Each inner call keeps its own existing `@Transactional` boundary; the orchestrator itself stays non-transactional so one item's failure never rolls back another's success. |
| Structured output | Ollama's `format` field (JSON schema → GBNF grammar) | Guarantees the response **parses and matches the schema's shape**. Does **not** guarantee the extracted values are factually correct — that's a separate, unsolved problem (see Anti-goals in the design doc). The schema itself carries an explicit, nullable `unmatchedFragments`/ambiguous-reference field as the actual safeguard, not a confidence score. |
| Integration | `java.net.http.HttpClient`, no SDK | Matches the exact pattern already established for the PedigreeDraw integration (`PedigreeDiagramService`) — no new dependency, same team conventions. |
| Auth | None | Ollama runs unauthenticated, on infrastructure this team controls — there is nothing to authenticate to, which is itself part of why this satisfies the privacy requirement. |
| Config | `ai.extraction.ollama.base-url` / `.model` / `.timeout-ms` in `application.yml` | Model name is externalized config, not hardcoded — swapping to Qwen2.5-14B or a newer generation (Qwen3) later is a one-line config change plus an `ollama pull`, not a code change. |

### Explicitly rejected / deferred, with reasons

| Option | Status | Reason |
|---|---|---|
| Google Gemini (cloud API) | **Rejected** — this was the original decision, reversed | Cannot satisfy "never exposed to a third party," regardless of enterprise tier. |
| Azure OpenAI / AWS Bedrock / Anthropic enterprise | **Rejected**, same category | Same structural issue — compliance guarantees ≠ no third-party processing. |
| Classical NLP (spaCy, Stanza, Flair) | **Rejected** as a complete solution | No relation-extraction capability for family relationships at all; only generic entity tagging. Could still be a disease/date-tagging helper, not evaluated as one yet. |
| Clinical NLP toolkits (scispaCy, MedCAT, cTAKES, MetaMap) | **Rejected** as a complete solution | Solve patient-self clinical concept tagging, zero family-relationship capability. |
| vLLM | **Deferred, not rejected** | More production-robust (higher throughput, pluggable guided-decoding backends) but heavier to operate (GPU server, CUDA deps) — reconsider only if request volume makes single-instance Ollama a bottleneck. |
| Qwen2.5-14B / Qwen3 | **Deferred, not rejected** | Config-level upgrade once GPU-backed hardware is available; see `docs/ROADMAP.md` Phase 3. |
| Fine-tuning (LoRA/QLoRA) | **Deferred** | Recommended by research only once a few hundred labeled in-domain examples exist — not a launch prerequisite. |
| Browser speech-recognition API (Web Speech API) | **Rejected** | Defaults to cloud transcription on most browsers (e.g. Chrome sends audio to Google); an on-device opt-in exists but is inconsistent across browsers and not independently auditable. Voice input itself is **in scope** for this phase — via locally-hosted whisper.cpp instead (see the AI extraction stack table above), not deferred. |

## Deployment (recommended, not yet provisioned)

Given current scale (single extraction model, one QP backend instance), a Kubernetes/vLLM-grade
setup is overkill. Recommended minimum:

| Need | Tool |
|---|---|
| Containerize Ollama alongside existing services | Docker + Docker Compose |
| Keep Ollama running as a managed process | systemd (or Ollama's own default service install on Linux) |
| TLS/routing in front of the Ollama endpoint | Nginx or Traefik, same as any other internal service |
| Swap serving backend later without touching app code | LiteLLM proxy (optional) — single OpenAI-compatible endpoint in front of Ollama/vLLM/a future cloud fallback |
| GPU/throughput metrics, if/when it matters | Prometheus + `dcgm-exporter`, paired with vLLM's native `/metrics` endpoint if that migration happens |

**Escalate only if needed:** Kubernetes + NVIDIA GPU Operator + KServe/Triton, if multi-node GPU
scheduling or autoscaling ever becomes a real requirement. Not justified at current scale.

## Process/documentation tooling (established convention, carried forward)

- **Admin content** (workflows/templates/questions): dev-DB-only, live data, changed via `curl`
  against the running admin API — no Liquibase seed/migration, no seeder class.
- **Schema changes**: Liquibase changesets only, next number currently 034+.
- **Design docs**: `docs/superpowers/specs/YYYY-MM-DD-<slug>-design.md` + matching
  `docs/superpowers/plans/YYYY-MM-DD-<slug>.md`, dated pairs, committed to the repo.
- **TDD**: every code task follows write-failing-test → verify fail → implement → verify pass →
  commit. No exceptions documented so far in this codebase's history.
