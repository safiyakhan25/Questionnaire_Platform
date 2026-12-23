# Pedigree-First Intake (Phase 2) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a patient describe their family in free text or voice and have AI extraction turn it into a reviewable draft the patient confirms before anything is saved, persisted through a single backend confirmation-orchestration endpoint; front-load family-tree-building ahead of medical-history content; replace "march through every workflow for every person" with a "remaining items" summary (with per-person completion indicators) that only lists the clinically-relevant gaps actually left; and let a patient add narrative detail about one person from inside any guided template without leaving the flow — fewer, shorter screens for the common case, no change to the underlying data model.

**Architecture:** Nothing in the data model or answer-writing pipeline changes. `Template.templateRule` / `Question.visibilityRule`, evaluated by the existing `ruleEngine.evaluate(rule, subject.facts())`, already gate what's shown; `PersonAnswerWriter`/`FamilyMemberAnswerWriter`'s generic `default -> mergeIntoAdditionalFacts(...)` branch already lets any new answer_key become a fact with zero new code. This plan (a) adds a locally-hosted speech-to-text service (whisper.cpp) and a `FamilyNarrativeExtractionService` calling a locally-hosted Ollama instance running Qwen2.5-7B (same `java.net.http.HttpClient` integration shape already established for PedigreeDraw) to turn a whole-family narrative — or a single template-scoped one — into a draft; (b) adds a single backend `NarrativeConfirmationService` that persists a confirmed draft through the existing, unchanged `FamilyMemberService`/`ParentChildRelationshipService`/`PartnerRelationshipService`/`AssessmentService.submitAnswer`, in dependency order, respecting the relationship auto-linking `FamilyMemberService.create()` already does internally, with per-item retry; (c) reorders existing admin content (workflows/templates) and seeds a handful of new questions so vital status and two relevance flags become real fact sources; (d) tightens two existing STRUCTURED questions' visibility to actually use those facts; and (e) adds a `remaining-items` endpoint (with per-subject completion percentage) + a small frontend summary that lets a patient jump straight to whatever's still missing, reusing `resumeAtTemplate` unchanged.

**Tech Stack:** Backend: Spring Boot 4.1, Java 21, Jackson 3 (`tools.jackson.*`), Lombok, `@SpringBootTest`/`@Transactional` integration tests (this codebase's only test style — no unit-test-with-mocks convention exists here, don't introduce one), `java.net.http.HttpClient` for the Ollama and whisper.cpp calls (no new SDK dependency, matching the PedigreeDraw integration's own precedent). Frontend: Vite, React 19, Tailwind, Vitest + Testing Library, plain `fetch` (no new dependency), browser `MediaRecorder` for audio capture (no new dependency). External: none — extraction is served by a locally-hosted Ollama instance (`qwen2.5:7b`, grammar-constrained `format`/structured-output mode) and transcription by a locally-hosted whisper.cpp instance, both running on infrastructure this team controls, reached over plain HTTP with no API key, chosen specifically because this satisfies the non-negotiable "patient narrative (and audio) never reaches a third party" requirement (see `reports/Local AI extraction for pedigree data.md`) that disqualified the earlier Gemini-based decision and the browser's own speech-recognition API.

**Spec:** `docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md`

## Global Constraints

- The AI (local Qwen2.5-7B via Ollama) never writes to the database. It only ever returns a draft;
  persistence happens exclusively through `NarrativeConfirmationService` (Task 11), which itself
  only ever calls the existing `FamilyMemberService`, `ParentChildRelationshipService`,
  `PartnerRelationshipService`, and `AssessmentService.submitAnswer`. This is non-negotiable per the
  spec's top anti-goal (§5) — no task in this plan may give the extraction service its own write
  path.
- Patient narrative text and audio never leave this system — audio is sent only to a locally-hosted
  whisper.cpp instance, narrative text only to a locally-hosted Ollama instance, both on
  infrastructure this team controls, never to a third-party API or the browser's own speech-
  recognition API. This is the final, confirmed architecture (spec §Status/§6).
- The Ollama base URL/model and the whisper.cpp base URL are configuration (`application.yml` /
  environment), never hardcoded — no API key is needed for either since nothing external is called.
- `NarrativeConfirmationService` (Task 11) must not be wrapped in its own `@Transactional` — every
  inner service method it calls is already individually `@Transactional`; wrapping the orchestrator
  itself would make one item's failure roll back another's success via Spring's default
  propagation, which this plan's partial-failure design (spec §7.2) explicitly depends on not
  happening.
- `NarrativeConfirmationService` must call `ParentChildRelationshipService`/
  `PartnerRelationshipService` **only** for relationship types `FamilyMemberService.create()` does
  not already auto-link (siblings, grandparents, aunts/uncles, cousins, nieces/nephews) — calling
  either service for an already-auto-linked relationship type creates a duplicate row. This is the
  single most important correctness constraint in Task 11; see spec §2 and §7.2.
- No new database table or column. `deceased`/`deceasedDateTime` already exist on `Person`/`FamilyMember`; every other new fact (`cause_of_death`, `gender_transition_relevant`, `assisted_reproduction_relevant`) is a plain answer_key with no fixed column, so it lands in the existing `additionalFacts` JSONB bucket via each writer's already-shipped `mergeIntoAdditionalFacts` fallback (confirmed by reading `PersonAnswerWriter.java`/`FamilyMemberAnswerWriter.java`).
- All admin content changes (reordered `displayOrder`, new questions, changed `visibilityRule`) are **dev-DB-only, via the existing admin API** (`WorkflowController`/`TemplateController`/`QuestionController`) — this project has no Liquibase data-seed convention; workflows/templates/questions exist only as live rows, following the exact precedent of Task 11 in `docs/superpowers/plans/2026-11-01-structured-pedigree-questions.md`. These tasks change no repository file and need no `git add`.
- No change to `AnswerWriter`s, `PedigreeExportService`, `PedigreeDiagramService`, the `STRUCTURED` question mechanism, or any admin CRUD endpoint's shape.
- No change to the per-subject pass-independence model (`resolveSubject`, `advancePosition`) — the new summary only adds a better entry point into `resumeAtTemplate`, which is unchanged.
- A template-scoped narrative draft (Task 13) must never create a family member or relationship — only `ANSWER` items for the one already-known subject.
- Follow TDD (superpowers:test-driven-development) for every code task (Tasks 1-4, 8-14). Content-reseed tasks (5-7) are config, not code — they're proven via live `curl`/browser verification instead, per the same codebase's existing precedent.
- No git commit or push at any step — stage with `git add` at most (code tasks only; content-reseed tasks touch no repo file). The user commits and pushes herself.
- Existing `IN_PROGRESS` dev/test sessions are expected to become stale once workflows are reordered (spec §6.3) — this is pre-production data; Task 5 documents wiping them, it does not attempt to migrate them.

## Review Focus

- **Ollama or whisper.cpp is unreachable, times out, or returns something that doesn't match the
  expected schema** must degrade to a usable "nothing extracted/transcribed, use typed input or the
  guided form" state — never a crash or a dead end. Covered in Tasks 8 and 9.
- **A review-screen item the patient never confirms must never reach the database** — the single
  most safety-critical behavior in this plan; confirmed by a test that persists only the subset of
  draft items actually included in the confirm call. Covered in Task 12.
- **Confirming a draft where one family member's relationship type is already auto-linked by
  `FamilyMemberService.create()` must never also create an explicit `ParentChildRelationship`/
  `PartnerRelationship` row** — the real, previously-undiscovered correctness gap this revision
  exists to close. Covered in Task 11.
- **A drafted family member whose `scopeId` references another drafted (not-yet-persisted) family
  member must be created only after that scope is resolved to a real UUID** — and if the scope's own
  creation failed, the dependent item must be skipped and recorded as failed, never attempted with a
  missing reference. Covered in Task 11.
- **An ambiguous reference in the narrative (e.g. "my brother" with two already mentioned) must
  surface as something the patient resolves, never a silent guess** — covered by the
  `unmatchedFragments` contract being honored end-to-end, not just present in the DTO. Covered in
  Tasks 8 and 12.
- **A family member whose own pass hasn't started yet** (`FamilyMember.currentTemplate == null`) must still appear in `remaining-items` with their first applicable template listed — not be silently skipped because they have no answer history yet. Covered in Task 2.
- **A subject with zero applicable mandatory questions must show "no required questions," never a
  division-by-zero or a misleading 0%/100%.** Covered in Task 2.
- **A template-scoped narrative draft must never create a family member or relationship, even if the
  patient's text names one** — the scope restriction is enforced by the backend, not just by prompt
  wording. Covered in Task 13.
- **`GET remaining-items` on an unknown sessionId returns 404, not a 500 or an empty list** — matches every other `AssessmentService` method's `findSessionOrThrow` convention; a silent empty list would read as "nothing left to do" instead of "bad session". Covered in Task 2.

---

## File Structure

Backend (`QP/src/main/java/com/questionnaire/questionnaire_platform/`):
- Modify: `service/AssessmentService.java` — extract `missingAnswerKeys(...)` out of `validateTemplateCompletion`, add `remainingItems(UUID sessionId)` (with per-subject completion counts).
- Create: `dto/RemainingItemsResponse.java`, `dto/SubjectRemainingItems.java`, `dto/RemainingTemplateView.java`.
- Modify: `controller/AssessmentController.java` — add `GET /{sessionId}/remaining-items`, `POST /{sessionId}/narrative-extraction`, `POST /{sessionId}/transcribe`, `POST /{sessionId}/narrative-confirm`, `POST /{sessionId}/templates/{templateId}/narrative-extraction`.
- Create: `service/FamilyNarrativeExtractionService.java`, `dto/NarrativeExtractionDraft.java`, `dto/DraftFamilyMember.java`, `dto/DraftStructuredAnswer.java`.
- Create: `service/SpeechToTextService.java`, `dto/TranscriptionResponse.java`.
- Create: `service/NarrativeConfirmationService.java`, `dto/NarrativeConfirmationItem.java`, `dto/NarrativeConfirmRequest.java`, `dto/NarrativeConfirmationOutcome.java`, `dto/NarrativeConfirmationResult.java`.
- Create: `service/TemplateAnswerSchemaBuilder.java` (per-template JSON schema generation for Task 13).
- Modify: `src/main/resources/application.yml` — add `ai.extraction.ollama.*` and `ai.transcription.whisper.*` config (base URL, model, timeout — no API key).
- Test: `src/test/java/com/questionnaire/questionnaire_platform/service/RemainingItemsIntegrationTest.java`, `FamilyNarrativeExtractionServiceTest.java`, `SpeechToTextServiceTest.java`, `NarrativeConfirmationServiceTest.java`, `TemplateAnswerSchemaBuilderTest.java` (all new).

Frontend (`patient-portal/src/`):
- Modify: `api/client.js` — add `getRemainingItems(sessionId)`, `transcribeAudio(sessionId, audioBlob)`, `extractNarrative(sessionId, narrative)`, `extractTemplateNarrative(sessionId, templateId, familyMemberId, narrative)`, `confirmNarrativeDraft(sessionId, items)`.
- Create: `components/RemainingItemsModal.jsx`, `components/RemainingItemsModal.test.jsx`.
- Modify: `components/TemplateView.jsx`, `components/TemplateView.test.jsx` — add the new "Remaining items" button next to the existing "Pedigree Viewer" button; wire its "resume here" action through the existing subject-switch callback; add the per-template narrative box at the bottom of the rendered form.
- Create: `pages/NarrativeIntakePage.jsx`, `pages/NarrativeIntakePage.test.jsx` — the free-text + voice entry screen.
- Create: `pages/NarrativeReviewPage.jsx`, `pages/NarrativeReviewPage.test.jsx` — the draft review/confirm screen that persists via `confirmNarrativeDraft` and supports retrying only failed items.
- Create: `components/TemplateNarrativeBox.jsx`, `components/TemplateNarrativeBox.test.jsx` — the per-template free-text box.

Operational (dev DB only, no repo files):
- Task 5: reorder workflows/templates.
- Task 6: seed `deceased` / `deceased_date_time` / `cause_of_death` / `gender_transition_relevant` / `assisted_reproduction_relevant` questions.
- Task 7: tighten `GENDER_TRANSITION`/`ASSISTED_REPRODUCTION` visibility.
- Task 14: full live walkthrough (includes voice, the narrative flow, confirmation retry, and the per-template box).

---

### Task 1: Extract `missingAnswerKeys` from `validateTemplateCompletion`

**Files:**
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/AssessmentService.java:679-711` (the existing `validateTemplateCompletion` method)
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/AssessmentFlowIntegrationTest.java` (add tests; this is the existing file already covering `validateTemplateCompletion`'s behavior via `nextTemplate`)

**Interfaces:**
- Consumes: nothing new — same `questionRepository`, `ruleEngine`, `jsonColumnMapper`, `questionResponseRepository`, `answerValidator` fields `AssessmentService` already has.
- Produces: `List<String> missingAnswerKeys(QuestionnaireSession session, Template template, Subject subject)` — returns the answer_keys of every required, currently-visible, unanswered question for that subject in that template (empty list = complete). Task 2 calls this directly.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void missingAnswerKeysReturnsEmptyWhenEveryRequiredVisibleQuestionIsAnswered() {
    // reuse this file's existing session/template/question seeding helper for a template with
    // one required TEXT question; submit an answer to it; assert the production method returns
    // an empty list.
}

@Test
void missingAnswerKeysListsAnswerKeyOfAnUnansweredRequiredVisibleQuestion() {
    // same seeding, no answer submitted - assert the list contains exactly that question's answerKey.
}

@Test
void missingAnswerKeysIgnoresARequiredQuestionHiddenByVisibilityRule() {
    // a required question whose visibilityRule evaluates false against the subject's facts must
    // not appear, even though it's unanswered.
}
```

Make `missingAnswerKeys` package-private (not `private`) so this test, in the same package, can call it directly without reflection.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=AssessmentFlowIntegrationTest#missingAnswerKeysReturnsEmptyWhenEveryRequiredVisibleQuestionIsAnswered+missingAnswerKeysListsAnswerKeyOfAnUnansweredRequiredVisibleQuestion+missingAnswerKeysIgnoresARequiredQuestionHiddenByVisibilityRule`
Expected: FAIL — `missingAnswerKeys` doesn't exist yet.

- [ ] **Step 3: Extract the method**

Move the existing loop body into:

```java
List<String> missingAnswerKeys(QuestionnaireSession session, Template template, Subject subject) {
    List<String> missing = new ArrayList<>();
    for (Question question : questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(template.getId())) {
        // ... exact existing body, unchanged ...
    }
    return missing;
}
```

`validateTemplateCompletion` becomes:

```java
private void validateTemplateCompletion(QuestionnaireSession session, Template template, Subject subject) {
    List<String> missing = missingAnswerKeys(session, template, subject);
    if (!missing.isEmpty()) {
        throw new TemplateIncompleteException(
                "Template '" + template.getCode() + "' cannot be completed - required question(s) unanswered: "
                        + String.join(", ", missing));
    }
}
```

Pure extraction — no behavior change to any existing caller.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=AssessmentFlowIntegrationTest`
Expected: PASS, including the 3 new tests and every pre-existing test in this file.

- [ ] **Step 5: Run the full backend suite**

Run: `cd QP && mvn test`
Expected: PASS — a pure refactor must not move the total beyond the 3 added tests.

- [ ] **Step 6: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/service/AssessmentService.java \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/AssessmentFlowIntegrationTest.java
```

---

### Task 2: `GET /api/v1/assessment/{sessionId}/remaining-items`, with per-subject completion percentage

**Files:**
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/RemainingTemplateView.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/SubjectRemainingItems.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/RemainingItemsResponse.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/AssessmentService.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java`
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/RemainingItemsIntegrationTest.java`

**Interfaces:**
- Consumes: `missingAnswerKeys(...)` (Task 1), `applicableTemplatesInOrder(boolean forFamilyMember)` (existing, private — becomes package-private, same visibility change as Task 1), `resolveSubject(session, familyMemberId)` (existing), `familyMemberRepository.findAllByProbandIdOrderByCreatedAtAsc(UUID)` (existing), `findSessionOrThrow` (existing).
- Produces:
  ```java
  public record RemainingTemplateView(UUID templateId, String templateCode, String templateName) {}
  public record SubjectRemainingItems(
      UUID familyMemberId, String subjectLabel, List<RemainingTemplateView> remaining,
      int answeredMandatoryCount, int totalMandatoryCount, Integer completionPercentage) {}
      // completionPercentage is null (not 0) when totalMandatoryCount == 0 - frontend shows
      // "No required questions" in that case, never a division-by-zero or a misleading 0%.
  public record RemainingItemsResponse(List<SubjectRemainingItems> subjects) {}
  public RemainingItemsResponse remainingItems(UUID sessionId)
  ```
  Task 3 (frontend `getRemainingItems`) consumes this exact JSON shape.

- [ ] **Step 1: Write the failing integration tests**

```java
@SpringBootTest
@Transactional
class RemainingItemsIntegrationTest {

    @Test
    void returns404ForAnUnknownSession() {
        assertThatThrownBy(() -> assessmentService.remainingItems(UUID.randomUUID()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void listsTheProbandsOwnMissingRequiredQuestion() {
        // seed a session whose entry template has one required, visible, unanswered TEXT question
        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);
        SubjectRemainingItems proband = result.subjects().stream()
                .filter(s -> s.familyMemberId() == null).findFirst().orElseThrow();
        assertThat(proband.remaining()).extracting(RemainingTemplateView::templateCode).contains(theTemplateCode);
    }

    @Test
    void listsAFamilyMemberWhosePassHasNotStartedYetWithTheirFirstApplicableTemplate() {
        // add a family member via familyMemberService, never call currentTemplate/nextTemplate for them
        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);
        SubjectRemainingItems member = result.subjects().stream()
                .filter(s -> familyMemberId.equals(s.familyMemberId())).findFirst().orElseThrow();
        assertThat(member.remaining()).isNotEmpty();
    }

    @Test
    void neverListsAStructuredQuestionsTemplateSinceAllSevenAreOptional() {
        // seed a session reaching (but not answering) a template containing a STRUCTURED question
        // with validation: null (2026-11-01 convention)
        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);
        assertThat(result.subjects()).flatExtracting(SubjectRemainingItems::remaining)
                .extracting(RemainingTemplateView::templateCode)
                .doesNotContain(structuredTemplateCode);
    }

    @Test
    void aFullyAnsweredSessionHasNoRemainingItemsAndFullCompletionForEverySubject() {
        // drive a minimal session so every required question is answered
        RemainingItemsResponse result = assessmentService.remainingItems(sessionId);
        assertThat(result.subjects()).allSatisfy(s -> {
            assertThat(s.remaining()).isEmpty();
            if (s.totalMandatoryCount() > 0) {
                assertThat(s.completionPercentage()).isEqualTo(100);
            }
        });
    }

    @Test
    void reportsNoRequiredQuestionsRatherThanDividingByZeroWhenASubjectHasNoApplicableMandatoryQuestions() {
        // a subject (e.g. a freshly-added family member whose only applicable template so far has
        // no required questions) must get totalMandatoryCount == 0 and completionPercentage == null
        SubjectRemainingItems member = /* ... */;
        assertThat(member.totalMandatoryCount()).isZero();
        assertThat(member.completionPercentage()).isNull();
    }

    @Test
    void completionPercentageReflectsAnsweredOverTotalAcrossAllApplicableTemplatesNotJustOne() {
        // seed a subject with two applicable templates, each with one required question; answer
        // only one of the two
        SubjectRemainingItems subject = /* ... */;
        assertThat(subject.answeredMandatoryCount()).isEqualTo(1);
        assertThat(subject.totalMandatoryCount()).isEqualTo(2);
        assertThat(subject.completionPercentage()).isEqualTo(50);
    }
}
```

Look at `AssessmentFlowIntegrationTest`/`PedigreeExportServiceTest`'s seeding helpers first and reuse them — don't reinvent session/template/question fixtures.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=RemainingItemsIntegrationTest`
Expected: FAIL — `remainingItems`/the DTOs don't exist yet.

- [ ] **Step 3: Implement the DTOs, a mandatory-question-counting helper, and `remainingItems`**

```java
public RemainingItemsResponse remainingItems(UUID sessionId) {
    QuestionnaireSession session = findSessionOrThrow(sessionId);
    List<SubjectRemainingItems> subjects = new ArrayList<>();

    subjects.add(remainingForSubject(session, null, "You"));
    for (FamilyMember member : familyMemberRepository.findAllByProbandIdOrderByCreatedAtAsc(session.getPerson().getId())) {
        subjects.add(remainingForSubject(session, member.getId(), subjectLabelFor(member)));
    }
    return new RemainingItemsResponse(subjects);
}

private SubjectRemainingItems remainingForSubject(QuestionnaireSession session, UUID familyMemberId, String label) {
    Subject subject = resolveSubject(session, familyMemberId);
    List<Template> applicable = applicableTemplatesInOrder(familyMemberId != null).stream()
            .filter(template -> template.getTemplateRule() == null || ruleEngine.evaluate(template.getTemplateRule(), subject.facts()))
            .toList();

    List<RemainingTemplateView> remaining = applicable.stream()
            .filter(template -> !missingAnswerKeys(session, template, subject).isEmpty())
            .map(t -> new RemainingTemplateView(t.getId(), t.getCode(), t.getName()))
            .toList();

    int totalMandatory = 0;
    int answeredMandatory = 0;
    for (Template template : applicable) {
        MandatoryQuestionCounts counts = mandatoryQuestionCounts(session, template, subject);
        totalMandatory += counts.total();
        answeredMandatory += counts.answered();
    }
    Integer completionPercentage = totalMandatory == 0 ? null
            : (int) Math.round(100.0 * answeredMandatory / totalMandatory);

    return new SubjectRemainingItems(familyMemberId, label, remaining, answeredMandatory, totalMandatory, completionPercentage);
}

record MandatoryQuestionCounts(int total, int answered) {}

private MandatoryQuestionCounts mandatoryQuestionCounts(QuestionnaireSession session, Template template, Subject subject) {
    int total = 0;
    int answered = 0;
    for (Question question : questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(template.getId())) {
        String visibilityRule = question.getVisibilityRule();
        boolean visible = visibilityRule == null || ruleEngine.evaluate(visibilityRule, subject.facts());
        if (!visible) continue;
        JsonNode validation = jsonColumnMapper.read(question.getValidation());
        boolean required = validation != null && validation.path("required").asBoolean(false);
        if (!required) continue;
        total++;
        boolean isAnswered = questionResponseRepository
                .findTopBySessionIdAndQuestionIdAndRelationshipInstanceIdOrderByCreatedAtDesc(
                        session.getId(), question.getId(), subject.familyMemberId())
                .map(r -> answerValidator.isAnswered(jsonColumnMapper.read(r.getAnswerValue())))
                .orElse(false);
        if (isAnswered) answered++;
    }
    return new MandatoryQuestionCounts(total, answered);
}
```

`subjectLabelFor(FamilyMember)`: reuse whatever this codebase's existing label-building helper already is on the backend (check `FamilyMemberService`/`FamilyMemberRoleView` before writing a new one; otherwise a plain `member.getFirstName() + " " + member.getLastName()` fallback, trimmed, is fine).

Change `applicableTemplatesInOrder` and `missingAnswerKeys` from `private` to package-private (no other visibility change).

- [ ] **Step 4: Add the controller endpoint**

```java
@GetMapping("/{sessionId}/remaining-items")
public ResponseEntity<RemainingItemsResponse> remainingItems(@PathVariable UUID sessionId) {
    return ResponseEntity.ok(assessmentService.remainingItems(sessionId));
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=RemainingItemsIntegrationTest`
Expected: PASS, 7/7.

- [ ] **Step 6: Run the full backend suite**

Run: `cd QP && mvn test`
Expected: PASS.

- [ ] **Step 7: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/dto/RemainingTemplateView.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/SubjectRemainingItems.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/RemainingItemsResponse.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/service/AssessmentService.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/RemainingItemsIntegrationTest.java
```

---

### Task 3: `getRemainingItems` client function

**Files:**
- Modify: `patient-portal/src/api/client.js`
- Test: `patient-portal/src/api/client.test.js`

**Interfaces:**
- Consumes: `GET /api/v1/assessment/{sessionId}/remaining-items` (Task 2).
- Produces: `export const getRemainingItems = (sessionId) => request(...)`. Task 4 imports this.

- [ ] **Step 1: Write the failing test**, following this file's existing pattern for a simple GET:

```js
it('fetches remaining items for a session', async () => {
  fetchMock.mockResolvedValueOnce(jsonResponse({ subjects: [] }));
  const result = await getRemainingItems('s1');
  expect(fetchMock).toHaveBeenCalledWith(
    expect.stringContaining('/assessment/s1/remaining-items'),
    expect.any(Object),
  );
  expect(result).toEqual({ subjects: [] });
});
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd patient-portal && npx vitest run client.test.js`
Expected: FAIL — `getRemainingItems` is not exported.

- [ ] **Step 3: Add the function**

```js
export const getRemainingItems = (sessionId) =>
  request(`/assessment/${sessionId}/remaining-items`);
```

- [ ] **Step 4: Run to verify it passes**

Run: `cd patient-portal && npx vitest run client.test.js`
Expected: PASS.

- [ ] **Step 5: Stage**

```bash
git add patient-portal/src/api/client.js patient-portal/src/api/client.test.js
```

---

### Task 4: `RemainingItemsModal.jsx` (with completion %) + the new button in `TemplateView.jsx`

**Files:**
- Create: `patient-portal/src/components/RemainingItemsModal.jsx`
- Create: `patient-portal/src/components/RemainingItemsModal.test.jsx`
- Modify: `patient-portal/src/components/TemplateView.jsx`
- Modify: `patient-portal/src/components/TemplateView.test.jsx`

**Interfaces:**
- Consumes: `getRemainingItems(sessionId)` (Task 3); `resumeAtTemplate(sessionId, templateId, familyMemberId)` (existing, already imported by `TemplateView.jsx`); the subject-switch callback `TemplateView` already receives from `AssessmentPage` (read `TemplateView.jsx`'s current prop list before wiring, to match its exact existing name).
- Produces: `RemainingItemsModal({ sessionId, onResumeTemplate: (templateId, familyMemberId, label) => void, onClose: () => void })` — `onResumeTemplate` is called when the user clicks a remaining item; `TemplateView` owns actually calling `resumeAtTemplate` and switching the active subject.

- [ ] **Step 1: Write the failing component test**

```jsx
it('lists each subject\'s remaining templates with a completion badge and calls onResumeTemplate when one is clicked', async () => {
  vi.spyOn(client, 'getRemainingItems').mockResolvedValue({
    subjects: [
      { familyMemberId: null, subjectLabel: 'You', remaining: [{ templateId: 't1', templateCode: 'DEMOGRAPHICS', templateName: 'Demographics' }], answeredMandatoryCount: 1, totalMandatoryCount: 4, completionPercentage: 25 },
      { familyMemberId: 'fm1', subjectLabel: 'Mother', remaining: [], answeredMandatoryCount: 0, totalMandatoryCount: 0, completionPercentage: null },
    ],
  });
  const onResumeTemplate = vi.fn();
  render(<RemainingItemsModal sessionId="s1" onResumeTemplate={onResumeTemplate} onClose={vi.fn()} />);

  expect(await screen.findByText('Demographics')).toBeInTheDocument();
  expect(screen.getByText(/25%/)).toBeInTheDocument();
  expect(screen.queryByText('Mother')).not.toBeInTheDocument(); // nothing remaining -> not shown

  fireEvent.click(screen.getByText('Demographics'));
  expect(onResumeTemplate).toHaveBeenCalledWith('t1', null, 'You');
});

it('shows a plain message when nothing is remaining for anyone', async () => {
  vi.spyOn(client, 'getRemainingItems').mockResolvedValue({ subjects: [{ familyMemberId: null, subjectLabel: 'You', remaining: [], answeredMandatoryCount: 0, totalMandatoryCount: 0, completionPercentage: null }] });
  render(<RemainingItemsModal sessionId="s1" onResumeTemplate={vi.fn()} onClose={vi.fn()} />);
  expect(await screen.findByText(/nothing left/i)).toBeInTheDocument();
});
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd patient-portal && npx vitest run RemainingItemsModal`
Expected: FAIL — component doesn't exist.

- [ ] **Step 3: Implement `RemainingItemsModal.jsx`**

Fetch on mount (same `useEffect` + loading/error state shape as `PedigreeViewerModal.jsx` — read it first and match its structure). Render one section per subject whose `remaining.length > 0`, each with a completion badge (`${completionPercentage}%` when not null, else "No required questions"), each remaining template as a clickable row calling `onResumeTemplate(templateId, familyMemberId, subjectLabel)`. If every subject's `remaining` is empty, render a plain "Nothing left — the pedigree is complete" message instead.

- [ ] **Step 4: Run to verify it passes**

Run: `cd patient-portal && npx vitest run RemainingItemsModal`
Expected: PASS.

- [ ] **Step 5: Write the failing `TemplateView` test for the new button + wiring**

```jsx
it('opens the remaining-items modal and resumes the clicked template for the right subject', async () => {
  fireEvent.click(await screen.findByRole('button', { name: /remaining items/i }));
  fireEvent.click(await screen.findByText('Demographics'));
  await waitFor(() => expect(client.resumeAtTemplate).toHaveBeenCalledWith('s1', 't1', null));
});
```

- [ ] **Step 6: Run to verify it fails**

Run: `cd patient-portal && npx vitest run TemplateView`
Expected: FAIL — no "Remaining items" button yet.

- [ ] **Step 7: Add the button and wiring in `TemplateView.jsx`**

Add a "Remaining items" button in the same sticky-bottom-left column as the existing "Pedigree Viewer" button. Its click opens `RemainingItemsModal`; `onResumeTemplate` calls `resumeAtTemplate(sessionId, templateId, familyMemberId)`, then — if `familyMemberId` differs from the currently active subject — calls the existing subject-switch callback before the modal closes.

- [ ] **Step 8: Run to verify it passes**

Run: `cd patient-portal && npx vitest run TemplateView`
Expected: PASS.

- [ ] **Step 9: Run the full frontend suite**

Run: `cd patient-portal && npx vitest run && npm run lint --silent`
Expected: all pass, lint clean.

- [ ] **Step 10: Stage**

```bash
git add patient-portal/src/components/RemainingItemsModal.jsx \
        patient-portal/src/components/RemainingItemsModal.test.jsx \
        patient-portal/src/components/TemplateView.jsx \
        patient-portal/src/components/TemplateView.test.jsx
```

---

### Task 5: Reorder workflows so tree-building precedes medical history (dev DB only)

**Files:** none (dev-DB-only, via the admin API — no repo files change, no `git add`).

**Interfaces:**
- Consumes: `GET /api/v1/admin/workflows` and `PUT /api/v1/admin/workflow/{id}` (existing `WorkflowController`, unchanged).

- [ ] **Step 1: Start the backend**

Run (background): `cd QP && ./mvnw.cmd spring-boot:run -Dspring-boot.run.arguments=--server.port=8081 -Dmaven.test.skip=true`

- [ ] **Step 2: List current workflows and their `displayOrder`**

```bash
curl -s http://localhost:8081/api/v1/admin/workflows | python -m json.tool
```

Identify the workflow containing `FAMILY_MEMBER_HUB` (family-formation) and the workflow containing `DEMOGRAPHICS` (personal-details) — note their current `displayOrder` values and every other workflow's.

- [ ] **Step 3: `PUT` each workflow's `displayOrder`** so the family-formation workflow is lowest, the personal-details (demographics) workflow is second-lowest, and every medical-history/other workflow keeps its existing relative order after them. One `curl -X PUT http://localhost:8081/api/v1/admin/workflow/{id}` per changed workflow, body `{"name": <unchanged>, "description": <unchanged>, "displayOrder": <new value>}` (look up each workflow's current `name`/`description` via `GET /api/v1/admin/workflow/{id}` first, since `PUT` replaces the whole row).

- [ ] **Step 4: Verify the new order**

```bash
curl -s http://localhost:8081/api/v1/admin/workflows | python -m json.tool
```

Confirm `displayOrder` now sorts family-formation, then personal-details, then everything else in its prior relative order.

- [ ] **Step 5: Wipe dev/test sessions**

```bash
PGPASSWORD=questionnaire_app_pw "/c/Program Files/PostgreSQL/18/bin/psql.exe" -U questionnaire_app -d questionnaire_platform_final -c "SELECT id FROM questionnaire_session;"
```

For each session id, `DELETE /api/v1/assessment/{sessionId}` (existing endpoint) rather than raw SQL, so every dependent row is cleaned up the same way `AssessmentService.deleteSession` already guarantees.

No `git add` — this task changes only the dev database.

---

### Task 6: Seed the vital-status and relevance-flag questions (dev DB only)

**Files:** none (dev-DB-only).

**Interfaces:**
- Consumes: `POST /api/v1/admin/template/{templateId}/questions` (existing `QuestionController`, unchanged).

- [ ] **Step 1: Find the `DEMOGRAPHICS` template's id**

```bash
curl -s http://localhost:8081/api/v1/admin/workflow/{personalDetailsWorkflowId}/templates | python -m json.tool
```

- [ ] **Step 2: Check current max `displayOrder`** among `DEMOGRAPHICS`'s existing questions

```bash
curl -s http://localhost:8081/api/v1/admin/template/{demographicsTemplateId}/questions | python -m json.tool
```

- [ ] **Step 3: `POST` the five new questions**, `displayOrder` continuing after the existing max:

1. `{"answerKey": "deceased", "text": "Is this person deceased?", "type": "RADIO", "displayOrder": N, "options": [{"label":"Yes","value":true},{"label":"No","value":false}], "validation": {"required": true}}`
2. `{"answerKey": "deceased_date_time", "text": "Date of death (if known)", "type": "DATE", "displayOrder": N+1, "validation": {"required": true}, "visibilityRule": {"field": "deceased", "equals": true}}`
3. `{"answerKey": "cause_of_death", "text": "Cause of death (if known)", "type": "TEXT", "displayOrder": N+2, "validation": {"required": true}, "visibilityRule": {"field": "deceased", "equals": true}}`
4. `{"answerKey": "gender_transition_relevant", "text": "Is there anything relevant about this person's gender identity to record?", "type": "RADIO", "displayOrder": N+3, "options": [{"label":"Yes","value":true},{"label":"No","value":false}], "validation": {"required": false}}`
5. `{"answerKey": "assisted_reproduction_relevant", "text": "Was this person conceived via assisted reproduction or surrogacy?", "type": "RADIO", "displayOrder": N+4, "options": [{"label":"Yes","value":true},{"label":"No","value":false}], "validation": {"required": false}}`

Check the exact `visibilityRule` JSON shape against an existing seeded question's `visibilityRule` first — don't guess the shape from this plan alone; confirm against a real example before sending.

- [ ] **Step 4: Verify via `GET`**, one call per new question id, confirming `type`/`options`/`validation`/`visibilityRule` match exactly what was sent.

No `git add` — dev database only.

---

### Task 7: Tighten `GENDER_TRANSITION`/`ASSISTED_REPRODUCTION` visibility (dev DB only)

**Files:** none (dev-DB-only).

**Interfaces:**
- Consumes: `PUT /api/v1/admin/question/{id}` (existing, unchanged).

- [ ] **Step 1: Find the `gender_transition` and `assisted_reproduction` questions' ids**

```bash
PGPASSWORD=questionnaire_app_pw "/c/Program Files/PostgreSQL/18/bin/psql.exe" -U questionnaire_app -d questionnaire_platform_final -c "SELECT id, answer_key, visibility_rule FROM question WHERE answer_key IN ('gender_transition','assisted_reproduction');"
```

- [ ] **Step 2: `PUT` each with a `visibilityRule`** referencing the matching flag from Task 6, body otherwise unchanged (`GET` each question first to copy its current fields verbatim, since `PUT` replaces the whole row).

- [ ] **Step 3: Verify via `GET`** that both questions now carry the new `visibilityRule`.

No `git add` — dev database only.

---

### Task 8: `FamilyNarrativeExtractionService` — local Ollama call, whole-family draft out, never a direct DB write

**Files:**
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionService.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeExtractionDraft.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/DraftFamilyMember.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/DraftStructuredAnswer.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java`
- Modify: `QP/src/main/resources/application.yml`
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionServiceTest.java`

**Interfaces:**
- Consumes: nothing from earlier tasks in this plan — standalone call-out service, same independence `PedigreeDiagramService` already has.
- Produces:
  ```java
  public record DraftStructuredAnswer(String answerKey, JsonNode value) {} // same answerKey/value shape /answer already accepts
  public record DraftFamilyMember(
      String itemRef, String label, RelationshipType relationshipType, MaternalPaternalSideType maternalPaternalSide,
      String scopeItemRef, // draft-local reference to another DraftFamilyMember's itemRef; null = proband
      Boolean deceased, String deceasedDateTime, String causeOfDeath,
      List<DraftStructuredAnswer> structuredAnswers) {}
  public record NarrativeExtractionDraft(
      List<DraftStructuredAnswer> probandAnswers, List<DraftFamilyMember> familyMembers,
      List<String> unmatchedFragments, boolean degraded, String degradedReason) {}
  public NarrativeExtractionDraft extract(String narrative)
  ```
  `itemRef` is assigned by this service (a simple sequential string per draft, e.g. `"fm-1"`, `"fm-2"`) so Task 11's orchestrator and Task 12's frontend can reference drafted-but-not-yet-persisted people by a stable key. Task 9/10 (frontend) and Task 11 (backend orchestrator) consume this exact shape.

- [ ] **Step 1: Write the failing tests using a local fake HTTP server standing in for Ollama**

Same technique as `PedigreeDiagramServiceTest` (2026-11-02 plan, Task 1): a `com.sun.net.httpserver.HttpServer` bound to an ephemeral port, started in `@BeforeEach`/stopped in `@AfterEach`, with `ai.extraction.ollama.base-url` overridden via `@DynamicPropertySource`.

```java
@SpringBootTest
class FamilyNarrativeExtractionServiceTest {
    // fakeServer setup identical in shape to PedigreeDiagramServiceTest's

    @Test
    void parsesAWellFormedOllamaResponseIntoADraft() {
        // fakeServer returns 200 with a hand-written Ollama /api/generate response whose
        // "response" field is a JSON string matching NarrativeExtractionDraft's shape for one
        // family member ("Mother", MOTHER, MATERNAL, deceased=false, itemRef="fm-1")
        NarrativeExtractionDraft draft = service.extract("My mother is alive and healthy.");
        assertThat(draft.degraded()).isFalse();
        assertThat(draft.familyMembers()).hasSize(1);
        assertThat(draft.familyMembers().get(0).relationshipType()).isEqualTo(RelationshipType.MOTHER);
    }

    @Test
    void assignsADraftLocalScopeReferenceWhenOneDraftedPersonIsRelativeToAnother() {
        // fakeServer response includes two family members, the second's scopeItemRef equal to the
        // first's itemRef (e.g. a maternal grandmother added relative to the mother)
        NarrativeExtractionDraft draft = service.extract("My mother's mother, my grandmother, is alive.");
        assertThat(draft.familyMembers().get(1).scopeItemRef()).isEqualTo(draft.familyMembers().get(0).itemRef());
    }

    @Test
    void degradesGracefullyWhenOllamaIsUnreachable() {
        NarrativeExtractionDraft draft = service.extract("anything");
        assertThat(draft.degraded()).isTrue();
        assertThat(draft.familyMembers()).isEmpty();
    }

    @Test
    void degradesGracefullyOnAMalformedOllamaResponse() {
        // fakeServer returns 200 with valid JSON that is NOT a NarrativeExtractionDraft shape
        NarrativeExtractionDraft draft = service.extract("anything");
        assertThat(draft.degraded()).isTrue();
    }

    @Test
    void surfacesAnAmbiguousReferenceAsAnUnmatchedFragmentRatherThanGuessing() {
        NarrativeExtractionDraft draft = service.extract("I have two brothers. My brother has diabetes.");
        assertThat(draft.unmatchedFragments()).isNotEmpty();
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=FamilyNarrativeExtractionServiceTest`
Expected: FAIL — service/DTOs don't exist yet.

- [ ] **Step 3: Implement the three DTOs and `FamilyNarrativeExtractionService`**

Constructor takes `@Value("${ai.extraction.ollama.base-url}") String baseUrl`, `@Value("${ai.extraction.ollama.model}") String model`, `@Value("${ai.extraction.ollama.timeout-ms}") long timeoutMs`, builds one `HttpClient` in the constructor. `extract(String narrative)`:

1. Build the Ollama `/api/generate` request body: `{"model": <model>, "prompt": <prompt + narrative>, "stream": false, "format": <JSON schema matching NarrativeExtractionDraft>}`. The exact prompt wording and `format` schema are this task's highest-judgment work (spec §8) — write a prompt that explicitly instructs the model to (a) only extract relatives explicitly mentioned, (b) use exactly the existing `RelationshipType`/`MaternalPaternalSideType` enum values, (c) assign each family member a stable `itemRef` and reference another drafted person's `itemRef` as `scopeItemRef` when the narrative establishes a relationship relative to them rather than the proband, (d) emit an `unmatchedFragments` entry instead of guessing whenever a reference is ambiguous, and (e) never invent a detail not present in the narrative. Keep the schema to a conservative JSON Schema subset — llama.cpp/Ollama's schema-to-grammar conversion silently ignores unsupported keywords (`prefixItems`, unanchored `pattern`, remote `$ref`) rather than erroring.
2. `POST {baseUrl}/api/generate`, `HttpResponse.BodyHandlers.ofString()`. No auth header.
3. On `IOException`/`InterruptedException`/timeout, or a non-2xx status: return `new NarrativeExtractionDraft(List.of(), List.of(), List.of(), true, <reason>)` — never throw.
4. On 200: parse the response body's `"response"` field (a JSON string) as JSON, deserialize into `NarrativeExtractionDraft`. On any parse/shape failure, same degraded-return as step 3. This step validates the model's output against `NarrativeExtractionDraft`'s shape only — it does not and cannot validate that the *values* are factually correct.

- [ ] **Step 4: Add the controller endpoint**

```java
@PostMapping("/{sessionId}/narrative-extraction")
public ResponseEntity<NarrativeExtractionDraft> extractNarrative(@PathVariable UUID sessionId,
                                                                    @RequestBody NarrativeExtractionRequest request) {
    return ResponseEntity.ok(familyNarrativeExtractionService.extract(request.narrative()));
}
```

(`NarrativeExtractionRequest` is a one-field `record NarrativeExtractionRequest(String narrative) {}`.)

Add to `application.yml`:
```yaml
ai:
  extraction:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      model: qwen2.5:7b
      timeout-ms: 15000
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=FamilyNarrativeExtractionServiceTest`
Expected: PASS, 5/5.

- [ ] **Step 6: Run the full backend suite**

Run: `cd QP && mvn test`
Expected: PASS.

- [ ] **Step 7: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionService.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeExtractionDraft.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/DraftFamilyMember.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/DraftStructuredAnswer.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java \
        QP/src/main/resources/application.yml \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionServiceTest.java
```

---

### Task 9: `SpeechToTextService` — local whisper.cpp call, transcript out

**Files:**
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/SpeechToTextService.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/TranscriptionResponse.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java`
- Modify: `QP/src/main/resources/application.yml`
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/SpeechToTextServiceTest.java`

**Interfaces:**
- Consumes: nothing from earlier tasks — standalone, same shape as Task 8.
- Produces:
  ```java
  public record TranscriptionResponse(String transcript, boolean degraded, String degradedReason) {}
  public TranscriptionResponse transcribe(byte[] audio, String contentType)
  ```
  Task 10 (frontend) consumes this exact shape via the new `/transcribe` endpoint.

- [ ] **Step 1: Write the failing tests using a local fake HTTP server standing in for whisper.cpp**

Same fake-HTTP-server technique as Task 8.

```java
@SpringBootTest
class SpeechToTextServiceTest {

    @Test
    void returnsTheTranscriptFromAWellFormedWhisperResponse() {
        // fakeServer returns 200 with {"text": "My mother is alive."}
        TranscriptionResponse result = service.transcribe(sampleAudioBytes, "audio/webm");
        assertThat(result.degraded()).isFalse();
        assertThat(result.transcript()).isEqualTo("My mother is alive.");
    }

    @Test
    void degradesGracefullyWhenWhisperIsUnreachable() {
        TranscriptionResponse result = service.transcribe(sampleAudioBytes, "audio/webm");
        assertThat(result.degraded()).isTrue();
        assertThat(result.transcript()).isEmpty();
    }

    @Test
    void degradesGracefullyOnATimeout() {
        // fakeServer handler sleeps past the configured timeout-ms before responding
        TranscriptionResponse result = service.transcribe(sampleAudioBytes, "audio/webm");
        assertThat(result.degraded()).isTrue();
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=SpeechToTextServiceTest`
Expected: FAIL — service/DTO don't exist yet.

- [ ] **Step 3: Implement `TranscriptionResponse` and `SpeechToTextService`**

Constructor takes `@Value("${ai.transcription.whisper.base-url}")`, `@Value("${ai.transcription.whisper.timeout-ms}")`, builds one `HttpClient`. `transcribe(byte[] audio, String contentType)`:
1. `POST {baseUrl}/transcribe` (or whatever endpoint path the chosen whisper.cpp server binding exposes — confirm against the actual local whisper.cpp HTTP server's real route before wiring this, don't assume `/transcribe` is universal), body = raw audio bytes, header `Content-Type: <contentType>`. No auth header.
2. On `IOException`/`InterruptedException`/timeout or non-2xx: return `new TranscriptionResponse("", true, <reason>)` — never throw, same discipline as Task 8.
3. On 200: parse the response body's transcript field (confirm the exact field name against the real whisper.cpp server response shape — don't guess) into `TranscriptionResponse(transcript, false, null)`. On any parse failure, same degraded-return as step 2.

- [ ] **Step 4: Add the controller endpoint**

```java
@PostMapping(value = "/{sessionId}/transcribe", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
public ResponseEntity<TranscriptionResponse> transcribe(@PathVariable UUID sessionId,
                                                           @RequestBody byte[] audio,
                                                           @RequestHeader("Content-Type") String contentType) {
    return ResponseEntity.ok(speechToTextService.transcribe(audio, contentType));
}
```

Add to `application.yml`:
```yaml
ai:
  transcription:
    whisper:
      base-url: ${WHISPER_BASE_URL:http://localhost:8090}
      timeout-ms: 15000
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=SpeechToTextServiceTest`
Expected: PASS, 3/3.

- [ ] **Step 6: Run the full backend suite**

Run: `cd QP && mvn test`
Expected: PASS.

- [ ] **Step 7: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/service/SpeechToTextService.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/TranscriptionResponse.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java \
        QP/src/main/resources/application.yml \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/SpeechToTextServiceTest.java
```

---

### Task 10: `extractNarrative`/`transcribeAudio` client functions + `NarrativeIntakePage.jsx` (typed and voice entry)

**Files:**
- Modify: `patient-portal/src/api/client.js`
- Test: `patient-portal/src/api/client.test.js`
- Create: `patient-portal/src/pages/NarrativeIntakePage.jsx`
- Create: `patient-portal/src/pages/NarrativeIntakePage.test.jsx`

**Interfaces:**
- Consumes: `POST /api/v1/assessment/{sessionId}/narrative-extraction` (Task 8), `POST /api/v1/assessment/{sessionId}/transcribe` (Task 9).
- Produces: `export const extractNarrative = (sessionId, narrative) => request(...)`, `export const transcribeAudio = (sessionId, audioBlob) => request(...)`; `NarrativeIntakePage({ sessionId, onDraftReady: (draft) => void, onSkip: () => void })`.

- [ ] **Step 1: Write the failing client tests**

```js
it('posts the narrative and returns the draft', async () => {
  fetchMock.mockResolvedValueOnce(jsonResponse({ probandAnswers: [], familyMembers: [], unmatchedFragments: [], degraded: false }));
  const result = await extractNarrative('s1', 'My mother is alive.');
  expect(fetchMock).toHaveBeenCalledWith(
    expect.stringContaining('/assessment/s1/narrative-extraction'),
    expect.objectContaining({ method: 'POST' }),
  );
  expect(result.degraded).toBe(false);
});

it('posts the audio blob and returns the transcript', async () => {
  fetchMock.mockResolvedValueOnce(jsonResponse({ transcript: 'My mother is alive.', degraded: false }));
  const result = await transcribeAudio('s1', new Blob(['x'], { type: 'audio/webm' }));
  expect(fetchMock).toHaveBeenCalledWith(
    expect.stringContaining('/assessment/s1/transcribe'),
    expect.objectContaining({ method: 'POST' }),
  );
  expect(result.transcript).toBe('My mother is alive.');
});
```

- [ ] **Step 2: Run to verify they fail** — `cd patient-portal && npx vitest run client.test.js` — FAIL, not exported.

- [ ] **Step 3: Add the functions**

```js
export const extractNarrative = (sessionId, narrative) =>
  request(`/assessment/${sessionId}/narrative-extraction`, { method: 'POST', body: { narrative } });

export const transcribeAudio = (sessionId, audioBlob) =>
  request(`/assessment/${sessionId}/transcribe`, {
    method: 'POST',
    body: audioBlob,
    headers: { 'Content-Type': audioBlob.type },
  });
```

- [ ] **Step 4: Run to verify they pass** — PASS.

- [ ] **Step 5: Write the failing `NarrativeIntakePage` tests**

```jsx
it('submits typed narrative and calls onDraftReady with the result', async () => {
  vi.spyOn(client, 'extractNarrative').mockResolvedValue({ degraded: false, familyMembers: [], probandAnswers: [], unmatchedFragments: [] });
  const onDraftReady = vi.fn();
  render(<NarrativeIntakePage sessionId="s1" onDraftReady={onDraftReady} onSkip={vi.fn()} />);

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'My mother is alive.' } });
  fireEvent.click(screen.getByText(/submit/i));

  await waitFor(() => expect(onDraftReady).toHaveBeenCalledWith(expect.objectContaining({ degraded: false })));
});

it('records audio, transcribes it into the text area, and lets the patient edit before submitting', async () => {
  vi.spyOn(client, 'transcribeAudio').mockResolvedValue({ transcript: 'My mother is alive.', degraded: false });
  render(<NarrativeIntakePage sessionId="s1" onDraftReady={vi.fn()} onSkip={vi.fn()} />);

  fireEvent.click(screen.getByRole('button', { name: /record/i }));
  fireEvent.click(screen.getByRole('button', { name: /stop/i })); // test harness mocks MediaRecorder to emit a fixed blob on stop

  expect(await screen.findByDisplayValue('My mother is alive.')).toBeInTheDocument();
});

it('offers a way to skip straight to the guided form', () => {
  const onSkip = vi.fn();
  render(<NarrativeIntakePage sessionId="s1" onDraftReady={vi.fn()} onSkip={onSkip} />);
  fireEvent.click(screen.getByText(/skip|use the form instead/i));
  expect(onSkip).toHaveBeenCalled();
});
```

Mock `window.MediaRecorder` for the recording test (a minimal fake emitting one `dataavailable` event with a fixed `Blob` on `.stop()`), following whatever mocking convention this project's test setup already uses for other browser APIs (check `src/test/setup.js` or equivalent first).

- [ ] **Step 6: Run to verify they fail** — FAIL, component doesn't exist.

- [ ] **Step 7: Implement `NarrativeIntakePage.jsx`**

A `<textarea>`, a record/stop button pair using `MediaRecorder` to capture a `Blob` then calling `transcribeAudio(sessionId, blob)` and setting the textarea's value to the returned transcript (editable afterward, same as any typed text), a submit button calling `extractNarrative` then `onDraftReady(result)`, a loading state while either call is in flight, and a visible "skip, use the guided form instead" link calling `onSkip`. If `transcribeAudio` returns `degraded: true`, show a message that transcription failed and the patient can type instead — never block typed submission.

- [ ] **Step 8: Run to verify they pass** — PASS.

- [ ] **Step 9: Stage**

```bash
git add patient-portal/src/api/client.js patient-portal/src/api/client.test.js \
        patient-portal/src/pages/NarrativeIntakePage.jsx patient-portal/src/pages/NarrativeIntakePage.test.jsx
```

---

### Task 11: `NarrativeConfirmationService` — backend confirmation orchestration, dependency order, per-item retry

This is the highest-judgment backend task in this plan (spec §7.2) — it is the piece that replaces the originally-assumed "frontend walks the draft" approach, and it is the one place a mistake silently corrupts the relationship graph (duplicate rows).

**Files:**
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/NarrativeConfirmationService.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationItem.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmRequest.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationOutcome.java`
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationResult.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java`
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/NarrativeConfirmationServiceTest.java`

**Interfaces:**
- Consumes: `FamilyMemberService.create(sessionId, FamilyMemberCreateRequest)` (existing, `@Transactional`), `ParentChildRelationshipService.create(...)`/`PartnerRelationshipService.create(...)` (existing, `@Transactional`, used **only** for relationship types outside `FamilyMemberService`'s auto-linked set), `AssessmentService.submitAnswer(sessionId, AnswerSubmitRequest)` (existing, `@Transactional`), `DuplicateResourceException` (existing).
- Produces:
  ```java
  public record NarrativeConfirmationItem(
      String itemRef, String type, // "FAMILY_MEMBER" | "ANSWER" | "PARENT_CHILD_RELATIONSHIP" | "PARTNER_RELATIONSHIP"
      RelationshipType relationshipType, MaternalPaternalSideType maternalPaternalSide, String scopeItemRef,
      String familyMemberItemRef, // for ANSWER: which drafted/resolved family member this answer is about; null = proband
      String answerKey, JsonNode answerValue,
      String parentItemRef, String childItemRef, // for explicit PARENT_CHILD_RELATIONSHIP
      String personAItemRef, String personBItemRef // for explicit PARTNER_RELATIONSHIP
  ) {}
  public record NarrativeConfirmRequest(List<NarrativeConfirmationItem> items) {}
  public record NarrativeConfirmationOutcome(String itemRef, String status, UUID createdId, String reason) {} // status: SUCCESS | FAILED
  public record NarrativeConfirmationResult(List<NarrativeConfirmationOutcome> outcomes) {}
  public NarrativeConfirmationResult confirm(UUID sessionId, NarrativeConfirmRequest request)
  ```
  Task 12 (frontend `NarrativeReviewPage`) and Task 13 (template-scoped confirm, `ANSWER` items only) both consume this exact shape. `itemRef` values are assigned by whoever builds the draft (Task 8's extraction service for `FAMILY_MEMBER` items; the frontend for any item it adds locally, e.g. an answer the patient typed directly into the review screen) and must be unique within one request.

- [ ] **Step 1: Write the failing integration tests**

```java
@SpringBootTest
@Transactional
class NarrativeConfirmationServiceTest {

    @Test
    void createsAFamilyMemberAndReportsItsCreatedId() {
        var request = new NarrativeConfirmRequest(List.of(
            new NarrativeConfirmationItem("fm-1", "FAMILY_MEMBER", RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL,
                null, null, null, null, null, null, null, null)));
        NarrativeConfirmationResult result = service.confirm(sessionId, request);
        assertThat(result.outcomes()).hasSize(1);
        assertThat(result.outcomes().get(0).status()).isEqualTo("SUCCESS");
        assertThat(result.outcomes().get(0).createdId()).isNotNull();
    }

    @Test
    void createsADependentFamilyMemberOnlyAfterItsScopeIsResolvedToARealId() {
        // "fm-2" (e.g. a maternal grandmother) has scopeItemRef = "fm-1" (the mother); neither is
        // persisted yet. Confirming both in one request (regardless of list order) must create
        // fm-1 first, resolve its real id, then create fm-2 with that real id as scopeId.
        var request = new NarrativeConfirmRequest(List.of(
            new NarrativeConfirmationItem("fm-2", "FAMILY_MEMBER", RelationshipType.GRANDMOTHER, MaternalPaternalSideType.MATERNAL,
                "fm-1", null, null, null, null, null, null, null),
            new NarrativeConfirmationItem("fm-1", "FAMILY_MEMBER", RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL,
                null, null, null, null, null, null, null, null)));
        NarrativeConfirmationResult result = service.confirm(sessionId, request);
        assertThat(result.outcomes()).allSatisfy(o -> assertThat(o.status()).isEqualTo("SUCCESS"));
    }

    @Test
    void doesNotCallTheExplicitRelationshipServiceForAnAlreadyAutoLinkedRelationshipType() {
        // spy/verify ParentChildRelationshipService.create / PartnerRelationshipService.create are
        // never invoked when the only FAMILY_MEMBER items use MOTHER/FATHER/CHILD/SPOUSE-style
        // relationshipTypes - confirms the single most important correctness constraint in this task.
        var request = new NarrativeConfirmRequest(List.of(
            new NarrativeConfirmationItem("fm-1", "FAMILY_MEMBER", RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL,
                null, null, null, null, null, null, null, null)));
        service.confirm(sessionId, request);
        verifyNoInteractions(parentChildRelationshipService, partnerRelationshipService);
    }

    @Test
    void callsTheExplicitRelationshipServiceForARelationshipTypeNotAutoLinked() {
        // a SIBLING-style family member plus an explicit PARENT_CHILD_RELATIONSHIP item linking
        // two already-created (or same-request-created) family members must result in exactly one
        // ParentChildRelationshipService.create call.
    }

    @Test
    void skipsAndRecordsFailureForAnItemDependingOnAFamilyMemberThatFailedToCreate() {
        // fm-1 deliberately triggers DuplicateResourceException (e.g. a second MOTHER under the
        // same scope already exists); fm-2 depends on fm-1 via scopeItemRef. fm-1's outcome is
        // FAILED; fm-2's outcome must also be FAILED with a reason naming the dependency, and
        // FamilyMemberService.create must never be called for fm-2.
    }

    @Test
    void recordsADuplicateRelationshipAsAnExpectedPerItemFailureNotAThrownException() {
        // seed a MOTHER already on record for this scope, then confirm a second MOTHER FAMILY_MEMBER
        // item - must come back as one FAILED outcome (DuplicateResourceException message), confirm()
        // itself must not throw.
    }

    @Test
    void createsAnAnswerForAResolvedFamilyMemberItemReferencedByItsItemRef() {
        // one FAMILY_MEMBER item "fm-1" plus one ANSWER item whose familyMemberItemRef = "fm-1" -
        // confirm the submitted AnswerSubmitRequest.familyMemberId equals fm-1's createdId, not null.
    }

    @Test
    void oneFailedItemDoesNotPreventIndependentItemsFromSucceeding() {
        // a duplicate-triggering FAMILY_MEMBER item alongside a completely independent one (no
        // scope dependency between them) - the independent one's outcome is SUCCESS regardless of
        // the other's order in the request list.
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=NarrativeConfirmationServiceTest`
Expected: FAIL — service/DTOs don't exist yet.

- [ ] **Step 3: Implement the DTOs and `NarrativeConfirmationService`**

`NarrativeConfirmationService` itself carries **no** class-level or method-level `@Transactional` (Global Constraints) — it is a plain `@Service` calling the already-`@Transactional` methods of its injected collaborators. `confirm(UUID sessionId, NarrativeConfirmRequest request)`:

1. Build a mutable `Map<String, UUID> resolvedIds` (itemRef → persisted id) and a mutable `Set<String> failedItemRefs`, plus a `List<NarrativeConfirmationOutcome> outcomes`.
2. Partition `request.items()` by `type`. Process `FAMILY_MEMBER` items first, in **dependency order**: repeatedly scan for an unprocessed `FAMILY_MEMBER` item whose `scopeItemRef` is either `null` or already present in `resolvedIds`/`failedItemRefs`; process it (create it if its scope resolved successfully, otherwise record it as a dependency-failure without calling the service); repeat until no more items can be processed in a pass (a genuine cycle — not expected from a real draft, but guard against an infinite loop by treating any item left unprocessed after a full pass makes no progress as failed with reason "unresolved dependency").
3. For each `FAMILY_MEMBER` item being created: resolve `scopeItemRef` to a `UUID` via `resolvedIds` (or `null` for proband scope); call `familyMemberService.create(sessionId, new FamilyMemberCreateRequest(item.relationshipType(), item.maternalPaternalSide(), resolvedScopeId))` inside a try/catch; on success, put `item.itemRef() -> response.id()` into `resolvedIds` and append a `SUCCESS` outcome; on `DuplicateResourceException` (or any other exception), append a `FAILED` outcome with the exception's message as `reason`, and add `item.itemRef()` to `failedItemRefs`.
4. For each explicit `PARENT_CHILD_RELATIONSHIP`/`PARTNER_RELATIONSHIP` item (used only for relationship types outside the auto-linked set — this plan does not call either service for any relationship already handled by step 3): resolve both referenced itemRefs via `resolvedIds`; if either is missing (never created, or in `failedItemRefs`), record a `FAILED` outcome ("depends on an item that was not created") without calling the service; otherwise call the matching service and record the outcome the same way as step 3.
5. For each `ANSWER` item: resolve `familyMemberItemRef` via `resolvedIds` (or `null` for the proband) — if it was provided but isn't in `resolvedIds`, record a `FAILED` dependency outcome without calling `submitAnswer`; otherwise resolve `answerKey` to a `questionId` (via the subject's currently-reachable templates — reuse `questionRepository`/whatever lookup Task 2's `mandatoryQuestionCounts`-style scan already uses to find a question by `answerKey` for a given template; if no existing repository finder matches an `answerKey` directly, add one, e.g. `questionRepository.findByTemplateIdAndAnswerKey(templateId, answerKey)`) and call `assessmentService.submitAnswer(sessionId, new AnswerSubmitRequest(questionId, item.answerValue(), resolvedFamilyMemberId))` inside the same try/catch pattern.
6. Return `new NarrativeConfirmationResult(outcomes)`.

- [ ] **Step 4: Add the controller endpoint**

```java
@PostMapping("/{sessionId}/narrative-confirm")
public ResponseEntity<NarrativeConfirmationResult> confirmNarrative(@PathVariable UUID sessionId,
                                                                       @RequestBody NarrativeConfirmRequest request) {
    return ResponseEntity.ok(narrativeConfirmationService.confirm(sessionId, request));
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=NarrativeConfirmationServiceTest`
Expected: PASS, 8/8.

- [ ] **Step 6: Run the full backend suite**

Run: `cd QP && mvn test`
Expected: PASS.

- [ ] **Step 7: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/service/NarrativeConfirmationService.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationItem.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmRequest.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationOutcome.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/dto/NarrativeConfirmationResult.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/NarrativeConfirmationServiceTest.java
```

---

### Task 12: `confirmNarrativeDraft` client function + `NarrativeReviewPage.jsx` — review, edit, confirm, retry

**Files:**
- Modify: `patient-portal/src/api/client.js`
- Test: `patient-portal/src/api/client.test.js`
- Create: `patient-portal/src/pages/NarrativeReviewPage.jsx`
- Create: `patient-portal/src/pages/NarrativeReviewPage.test.jsx`

**Interfaces:**
- Consumes: a `NarrativeExtractionDraft`-shaped prop (Task 8/10's output); `confirmNarrativeDraft(sessionId, items)` (new, this task).
- Produces: `export const confirmNarrativeDraft = (sessionId, items) => request(...)` returning a `NarrativeConfirmationResult`-shaped object; `NarrativeReviewPage({ sessionId, draft, onPersisted: () => void })` — on confirm, builds `NarrativeConfirmationItem`s from the (possibly edited) local copy of the draft and submits them in one call; on partial failure, lets the patient retry only the failed subset.

- [ ] **Step 1: Write the failing client test**

```js
it('posts the confirmation items and returns per-item outcomes', async () => {
  fetchMock.mockResolvedValueOnce(jsonResponse({ outcomes: [{ itemRef: 'fm-1', status: 'SUCCESS', createdId: 'id1', reason: null }] }));
  const result = await confirmNarrativeDraft('s1', [{ itemRef: 'fm-1', type: 'FAMILY_MEMBER' }]);
  expect(fetchMock).toHaveBeenCalledWith(
    expect.stringContaining('/assessment/s1/narrative-confirm'),
    expect.objectContaining({ method: 'POST' }),
  );
  expect(result.outcomes[0].status).toBe('SUCCESS');
});
```

- [ ] **Step 2: Run to verify it fails** — not exported.

- [ ] **Step 3: Add the function**

```js
export const confirmNarrativeDraft = (sessionId, items) =>
  request(`/assessment/${sessionId}/narrative-confirm`, { method: 'POST', body: { items } });
```

- [ ] **Step 4: Run to verify it passes** — PASS.

- [ ] **Step 5: Write the failing `NarrativeReviewPage` tests**

```jsx
const draft = { probandAnswers: [], unmatchedFragments: [], degraded: false, familyMembers: [
  { itemRef: 'fm-1', label: 'Mother', relationshipType: 'MOTHER', maternalPaternalSide: 'MATERNAL', scopeItemRef: null, deceased: false, deceasedDateTime: null, causeOfDeath: null, structuredAnswers: [] },
]};

it('renders each draft family member and lets one be removed before confirming', async () => {
  render(<NarrativeReviewPage sessionId="s1" draft={draft} onPersisted={vi.fn()} />);
  expect(await screen.findByText('Mother')).toBeInTheDocument();
});

it('on confirm, submits one FAMILY_MEMBER item per remaining draft entry in a single call, then calls onPersisted', async () => {
  const confirmSpy = vi.spyOn(client, 'confirmNarrativeDraft').mockResolvedValue({ outcomes: [{ itemRef: 'fm-1', status: 'SUCCESS', createdId: 'id1', reason: null }] });
  const onPersisted = vi.fn();
  render(<NarrativeReviewPage sessionId="s1" draft={draft} onPersisted={onPersisted} />);
  fireEvent.click(screen.getByText(/confirm/i));

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith('s1', expect.arrayContaining([
    expect.objectContaining({ itemRef: 'fm-1', type: 'FAMILY_MEMBER', relationshipType: 'MOTHER' }),
  ])));
  await waitFor(() => expect(onPersisted).toHaveBeenCalled());
});

it('removing a family member before confirming means it is never included in the confirm call', async () => {
  const confirmSpy = vi.spyOn(client, 'confirmNarrativeDraft').mockResolvedValue({ outcomes: [] });
  render(<NarrativeReviewPage sessionId="s1" draft={draft} onPersisted={vi.fn()} />);
  fireEvent.click(screen.getByLabelText(/remove.*mother/i));
  fireEvent.click(screen.getByText(/confirm/i));
  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith('s1', []));
});

it('shows which item failed and offers a retry that resubmits only the failed subset', async () => {
  const confirmSpy = vi.spyOn(client, 'confirmNarrativeDraft')
    .mockResolvedValueOnce({ outcomes: [{ itemRef: 'fm-1', status: 'FAILED', createdId: null, reason: 'duplicate' }] })
    .mockResolvedValueOnce({ outcomes: [{ itemRef: 'fm-1', status: 'SUCCESS', createdId: 'id1', reason: null }] });
  render(<NarrativeReviewPage sessionId="s1" draft={draft} onPersisted={vi.fn()} />);
  fireEvent.click(screen.getByText(/confirm/i));
  expect(await screen.findByText(/Mother.*duplicate|could not be saved/i)).toBeInTheDocument();

  fireEvent.click(screen.getByText(/retry/i));
  await waitFor(() => expect(confirmSpy).toHaveBeenNthCalledWith(2, 's1', expect.arrayContaining([
    expect.objectContaining({ itemRef: 'fm-1' }),
  ])));
});
```

- [ ] **Step 6: Run to verify they fail** — component doesn't exist.

- [ ] **Step 7: Implement `NarrativeReviewPage.jsx`**

Local editable copy of `draft.familyMembers` (array state, each item removable). On confirm, build one `NarrativeConfirmationItem` per remaining family member (`type: 'FAMILY_MEMBER'`, `itemRef`, `relationshipType`, `maternalPaternalSide`, `scopeItemRef`) plus one `ANSWER`-type item per `deceased`/`causeOfDeath`/`structuredAnswers` entry (`familyMemberItemRef` set to the owning family member's `itemRef`), and call `confirmNarrativeDraft(sessionId, items)` once. Render each outcome against its originating draft entry: `SUCCESS` entries show a saved indicator; `FAILED` entries show the `reason` and stay editable. A visible "Retry failed items" button resubmits only the items whose `itemRef`s are still `FAILED` (unchanged, or after the patient edits them) in a second `confirmNarrativeDraft` call. Call `onPersisted()` once every item's outcome is `SUCCESS` (or the patient explicitly dismisses remaining failures). Render `draft.unmatchedFragments` as a plain list alongside, no action required.

- [ ] **Step 8: Run to verify they pass.**

- [ ] **Step 9: Run the full frontend suite**

Run: `cd patient-portal && npx vitest run && npm run lint --silent`
Expected: all pass, lint clean.

- [ ] **Step 10: Stage**

```bash
git add patient-portal/src/api/client.js patient-portal/src/api/client.test.js \
        patient-portal/src/pages/NarrativeReviewPage.jsx patient-portal/src/pages/NarrativeReviewPage.test.jsx
```

---

### Task 13: Per-template narrative box — dynamic schema, scoped extraction, answer-only confirm

**Files:**
- Create: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/TemplateAnswerSchemaBuilder.java`
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionService.java` — add a template-scoped extraction method.
- Modify: `QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java`
- Modify: `patient-portal/src/api/client.js`
- Create: `patient-portal/src/components/TemplateNarrativeBox.jsx`
- Create: `patient-portal/src/components/TemplateNarrativeBox.test.jsx`
- Modify: `patient-portal/src/components/TemplateView.jsx`
- Test: `QP/src/test/java/com/questionnaire/questionnaire_platform/service/TemplateAnswerSchemaBuilderTest.java`

**Interfaces:**
- Consumes: `questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(templateId)` (existing), `FamilyNarrativeExtractionService`'s underlying Ollama-call mechanics (Task 8, generalized to accept an explicit schema + prompt rather than only its own fixed whole-family schema), `NarrativeConfirmationService.confirm(...)` (Task 11, called with only `ANSWER`-type items for the one known subject).
- Produces:
  ```java
  public JsonNode buildSchemaFor(UUID templateId) // TemplateAnswerSchemaBuilder
  public NarrativeExtractionDraft extractForTemplate(String narrative, UUID templateId, JsonNode schema) // FamilyNarrativeExtractionService
  ```
  Frontend: `extractTemplateNarrative(sessionId, templateId, familyMemberId, narrative)`; `TemplateNarrativeBox({ sessionId, templateId, familyMemberId, onConfirmed: () => void })`.

- [ ] **Step 1: Write the failing backend tests**

```java
class TemplateAnswerSchemaBuilderTest {
    @Test
    void buildsASchemaPropertyPerQuestionAnswerKeyOnTheTemplate() {
        // seed a template with two questions, answerKeys "deceased" (RADIO/boolean) and
        // "cause_of_death" (TEXT/string)
        JsonNode schema = builder.buildSchemaFor(templateId);
        assertThat(schema.path("properties").has("deceased")).isTrue();
        assertThat(schema.path("properties").has("cause_of_death")).isTrue();
    }

    @Test
    void excludesQuestionsFromOtherTemplates() {
        JsonNode schema = builder.buildSchemaFor(templateId);
        assertThat(schema.path("properties").has(otherTemplatesAnswerKey)).isFalse();
    }
}
```

```java
// in FamilyNarrativeExtractionServiceTest
@Test
void extractForTemplateNeverProducesAFamilyMemberOrRelationshipEvenIfTheNarrativeNamesOne() {
    // fakeServer's response, even if it hypothetically included family-member-shaped data, is
    // parsed against a schema that has no familyMembers property at all - assert the returned
    // NarrativeExtractionDraft-equivalent has no way to carry one (i.e. this method's return type
    // itself only carries answers, not family members - see Step 3's note on the return shape).
}

@Test
void extractForTemplateFlagsAnOutOfScopeFactAsUnmatchedRatherThanAssigningIt() {
    // narrative: "my brother also has diabetes" submitted against a template scoped to the
    // proband - assert it surfaces as unmatched, not as an answer.
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd QP && mvn test -Dtest=TemplateAnswerSchemaBuilderTest,FamilyNarrativeExtractionServiceTest`
Expected: FAIL.

- [ ] **Step 3: Implement `TemplateAnswerSchemaBuilder` and the extension to `FamilyNarrativeExtractionService`**

`TemplateAnswerSchemaBuilder.buildSchemaFor(UUID templateId)`: loads the template's questions via `questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc`, emits a JSON Schema object whose `properties` map each `answerKey` to a type inferred from `Question.type` (RADIO/boolean-options → boolean, DATE/TEXT → string, etc. — follow the same `AnswerType` derivation convention `AssessmentService` already uses elsewhere rather than inventing a new mapping), plus a fixed `unmatchedFragments: {type: array, items: {type: string}}` property. No `familyMembers` property exists in this schema at all — this is what structurally guarantees Task 13's "never creates a family member or relationship" constraint, not prompt wording alone.

`FamilyNarrativeExtractionService.extractForTemplate(String narrative, UUID templateId, JsonNode schema)`: same HTTP mechanics as `extract(String narrative)` (Task 8), but uses the passed-in `schema` as the `format` field and a prompt instructing the model to extract only facts about the one subject this box is scoped to, using only the given answer keys, flagging anything else as unmatched. Returns an `NarrativeExtractionDraft` whose `familyMembers` list is always empty by construction (no schema property exists for it to populate) and whose `probandAnswers`/structured answers carry whatever was extracted. Same degrade-on-failure discipline as Task 8.

- [ ] **Step 4: Add the controller endpoint**

```java
@PostMapping("/{sessionId}/templates/{templateId}/narrative-extraction")
public ResponseEntity<NarrativeExtractionDraft> extractTemplateNarrative(
        @PathVariable UUID sessionId, @PathVariable UUID templateId,
        @RequestBody TemplateNarrativeExtractionRequest request) {
    JsonNode schema = templateAnswerSchemaBuilder.buildSchemaFor(templateId);
    return ResponseEntity.ok(familyNarrativeExtractionService.extractForTemplate(request.narrative(), templateId, schema));
}
```

(`TemplateNarrativeExtractionRequest(String narrative, UUID familyMemberId)` — `familyMemberId` is carried through unused by extraction itself, per the "only the free text is sent to the model" constraint, but needed by the frontend to later build the right `ANSWER` items' `familyMemberItemRef`/known id.)

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd QP && mvn test -Dtest=TemplateAnswerSchemaBuilderTest,FamilyNarrativeExtractionServiceTest`
Expected: PASS.

- [ ] **Step 6: Run the full backend suite** — PASS.

- [ ] **Step 7: Write the failing frontend tests**

```js
// client.test.js
it('posts a template-scoped narrative and returns a draft', async () => {
  fetchMock.mockResolvedValueOnce(jsonResponse({ probandAnswers: [{ answerKey: 'cause_of_death', value: 'heart attack' }], familyMembers: [], unmatchedFragments: [], degraded: false }));
  const result = await extractTemplateNarrative('s1', 't1', null, 'He died of a heart attack.');
  expect(fetchMock).toHaveBeenCalledWith(expect.stringContaining('/assessment/s1/templates/t1/narrative-extraction'), expect.objectContaining({ method: 'POST' }));
  expect(result.probandAnswers).toHaveLength(1);
});
```

```jsx
// TemplateNarrativeBox.test.jsx
it('extracts, shows the result for review, and confirms only ANSWER items scoped to this subject', async () => {
  vi.spyOn(client, 'extractTemplateNarrative').mockResolvedValue({ probandAnswers: [{ answerKey: 'cause_of_death', value: 'heart attack' }], familyMembers: [], unmatchedFragments: [], degraded: false });
  const confirmSpy = vi.spyOn(client, 'confirmNarrativeDraft').mockResolvedValue({ outcomes: [{ itemRef: 'ans-1', status: 'SUCCESS', createdId: null, reason: null }] });
  const onConfirmed = vi.fn();
  render(<TemplateNarrativeBox sessionId="s1" templateId="t1" familyMemberId={null} onConfirmed={onConfirmed} />);

  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'He died of a heart attack.' } });
  fireEvent.click(screen.getByText(/extract|submit/i));
  expect(await screen.findByText(/heart attack/i)).toBeInTheDocument();

  fireEvent.click(screen.getByText(/confirm/i));
  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith('s1', expect.arrayContaining([
    expect.objectContaining({ type: 'ANSWER', answerKey: 'cause_of_death' }),
  ])));
  await waitFor(() => expect(onConfirmed).toHaveBeenCalled());
});
```

- [ ] **Step 8: Run to verify they fail.**

- [ ] **Step 9: Implement `extractTemplateNarrative` (client.js) and `TemplateNarrativeBox.jsx`**

`extractTemplateNarrative(sessionId, templateId, familyMemberId, narrative)` posts to the new endpoint. `TemplateNarrativeBox` renders the "Anything else you'd like to tell us about this person?" textarea, extracts on submit, shows the resulting answers (and any `unmatchedFragments`) for review, and on confirm builds one `ANSWER`-type `NarrativeConfirmationItem` per extracted answer (`familyMemberItemRef` resolved directly to the already-known `familyMemberId` prop, since this subject already exists — no `FAMILY_MEMBER` items are ever built here) and calls `confirmNarrativeDraft`.

- [ ] **Step 10: Run to verify they pass.**

- [ ] **Step 11: Wire `TemplateNarrativeBox` into `TemplateView.jsx`**

Add it below the existing question form, passing the current `templateId`/`familyMemberId`. Write one `TemplateView` test asserting the box renders and, on `onConfirmed`, triggers the same remaining-items refresh behavior Task 4 already wired for ordinary answer submission (reuse that existing refresh callback rather than adding a new one).

- [ ] **Step 12: Run the full frontend suite**

Run: `cd patient-portal && npx vitest run && npm run lint --silent`
Expected: all pass, lint clean.

- [ ] **Step 13: Stage**

```bash
git add QP/src/main/java/com/questionnaire/questionnaire_platform/service/TemplateAnswerSchemaBuilder.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/service/FamilyNarrativeExtractionService.java \
        QP/src/main/java/com/questionnaire/questionnaire_platform/controller/AssessmentController.java \
        QP/src/test/java/com/questionnaire/questionnaire_platform/service/TemplateAnswerSchemaBuilderTest.java \
        patient-portal/src/api/client.js \
        patient-portal/src/components/TemplateNarrativeBox.jsx \
        patient-portal/src/components/TemplateNarrativeBox.test.jsx \
        patient-portal/src/components/TemplateView.jsx
```

---

### Task 14: Full live walkthrough

**Files:** none.

- [ ] **Step 1:** Start the backend (port 8081), frontend (`npm run dev` in `patient-portal/`, port 5173), a local Ollama instance with `qwen2.5:7b` pulled (`ollama pull qwen2.5:7b && ollama serve`), and a local whisper.cpp server instance. Confirm `ai.extraction.ollama.base-url` and `ai.transcription.whisper.base-url` point at them.
- [ ] **Step 2:** Start a new session. Confirm the very first screen is the narrative intake, with a visible way to skip straight to the guided hub.
- [ ] **Step 3:** Record a short voice narrative mentioning one living relative, one deceased relative with a cause of death, a relative added relative to another already-mentioned relative (e.g. "my mother's mother"), and an ambiguous reference (e.g. "my brother" when two are never distinguished). Confirm the transcript appears and is editable; correct any transcription error.
- [ ] **Step 4:** Submit the (corrected) narrative for extraction. Confirm the review screen shows a plausible draft, the dependent relative is present, and the ambiguous reference surfaces under unmatched items rather than being guessed.
- [ ] **Step 5:** Remove one draft entry, then confirm. Verify via `GET /family-members` that only the entries left in the draft were actually created, and that the dependent relative's relationship was created correctly (check `GET /relationships/parent-child` and `/relationships/partners` show no duplicate row for an auto-linked relationship type).
- [ ] **Step 6:** Re-run a narrative that deliberately produces a duplicate singular relationship (e.g. a second "mother"). Confirm the review/confirmation screen shows that one item failed with a clear reason while every independent item still succeeds; retry after removing the duplicate and confirm it now succeeds.
- [ ] **Step 7:** Stop Ollama and repeat Step 4 — confirm the flow degrades to "nothing extracted, use the guided form" rather than erroring. Stop whisper.cpp (Ollama running again) and repeat Step 3's recording — confirm transcription degrades to "type it instead" without blocking the typed path. Restart both services.
- [ ] **Step 8:** Confirm the very first *guided* template reached (for anyone skipping the narrative, or for whatever the narrative didn't cover) is `DEMOGRAPHICS` (not a medical-history template).
- [ ] **Step 9:** Add one more family member via the hub directly. Confirm their own first template (via "Continue as X") is also `DEMOGRAPHICS`.
- [ ] **Step 10:** Answer `deceased = No` for the proband. Open "Remaining items" and confirm `deceased_date_time`/`cause_of_death` never render, `DEMOGRAPHICS` drops off the proband's list once answered, no `STRUCTURED` template ever appears, and the proband's completion percentage updates to reflect the answered question.
- [ ] **Step 11:** Answer `deceased = Yes` for a family member. Confirm `deceased_date_time`/`cause_of_death` now render and are required, and that subject's completion percentage reflects the two newly-applicable required questions.
- [ ] **Step 12:** Leave `gender_transition_relevant`/`assisted_reproduction_relevant` unanswered. Confirm `GENDER_TRANSITION`/`ASSISTED_REPRODUCTION` never block completion, never appear in Remaining Items, and never affect the completion percentage.
- [ ] **Step 13:** Answer `assisted_reproduction_relevant = Yes` for a family member. Confirm `ASSISTED_REPRODUCTION`'s STRUCTURED question now renders for that family member's own pass.
- [ ] **Step 14:** Use the per-template narrative box on a medical-history template to add a cause-of-death fact in plain language. Confirm it extracts only an answer for the currently-selected subject, requires review/confirm the same as the whole-family flow, and that mentioning a different person's name in the box surfaces as unmatched rather than silently misapplied.
- [ ] **Step 15:** Click a "Remaining items" entry for a different subject than the one active; confirm it switches subject and resumes at the right template.
- [ ] **Step 16:** Complete the session end to end; confirm `GET /pedigree-export` still produces a valid document, whether the data came from the whole-family narrative, the per-template narrative box, the guided path, or a mix of all three.

Report any mismatch before considering this plan done — this task is the only thing that proves the real admin-configured reordering, gating, voice capture, extraction, confirmation orchestration (including its duplicate-relationship and dependency-ordering behavior), and the per-template narrative box all work end to end together.

No `git add`.
