package com.questionnaire.questionnaire_platform.controller;

import com.questionnaire.questionnaire_platform.dto.AnswerSubmitRequest;
import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.CurrentTemplateResponse;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmRequest;
import com.questionnaire.questionnaire_platform.dto.NarrativeConfirmationResult;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionRequest;
import com.questionnaire.questionnaire_platform.dto.QuestionResponseView;
import com.questionnaire.questionnaire_platform.dto.TemplateAnswersConfirmRequest;
import com.questionnaire.questionnaire_platform.dto.TemplateNarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.dto.RemainingItemsResponse;
import com.questionnaire.questionnaire_platform.dto.SessionStatusResponse;
import com.questionnaire.questionnaire_platform.dto.SessionSummaryResponse;
import com.questionnaire.questionnaire_platform.dto.TranscriptionResponse;
import com.questionnaire.questionnaire_platform.dto.VisitedTemplateResponse;
import com.questionnaire.questionnaire_platform.service.AssessmentService;
import com.questionnaire.questionnaire_platform.service.FamilyNarrativeExtractionService;
import com.questionnaire.questionnaire_platform.service.NarrativeConfirmationService;
import com.questionnaire.questionnaire_platform.service.SpeechToTextService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/assessment")
@RequiredArgsConstructor
public class AssessmentController {

    private final AssessmentService assessmentService;
    private final FamilyNarrativeExtractionService familyNarrativeExtractionService;
    private final NarrativeConfirmationService narrativeConfirmationService;
    private final SpeechToTextService speechToTextService;

    @PostMapping("/start")
    public ResponseEntity<CurrentTemplateResponse> start(@RequestBody(required = false) AssessmentStartRequest request) {
        AssessmentStartRequest effective = request != null ? request : new AssessmentStartRequest(null);
        return ResponseEntity.ok(assessmentService.start(effective));
    }

    // For the landing page's session list. A literal path segment, resolved by Spring before the
    // /{sessionId} variable mapping below - same reasoning as FamilyMemberController's /reconciliation.
    @GetMapping("/sessions")
    public ResponseEntity<List<SessionSummaryResponse>> sessions() {
        return ResponseEntity.ok(assessmentService.listSessions());
    }

    @GetMapping("/{sessionId}/current-template")
    public ResponseEntity<CurrentTemplateResponse> currentTemplate(@PathVariable UUID sessionId,
                                                                      @RequestParam(required = false) UUID familyMemberId) {
        return ResponseEntity.ok(assessmentService.currentTemplate(sessionId, familyMemberId));
    }

    @PostMapping("/{sessionId}/answer")
    public ResponseEntity<QuestionResponseView> submitAnswer(@PathVariable UUID sessionId,
                                                               @Valid @RequestBody AnswerSubmitRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(assessmentService.submitAnswer(sessionId, request));
    }

    @PostMapping("/{sessionId}/next-template")
    public ResponseEntity<CurrentTemplateResponse> nextTemplate(@PathVariable UUID sessionId,
                                                                   @RequestParam(required = false) UUID familyMemberId) {
        return ResponseEntity.ok(assessmentService.nextTemplate(sessionId, familyMemberId));
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<SessionStatusResponse> status(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(assessmentService.status(sessionId));
    }

    // CRUD gap: there was previously no way to remove a session through the API at all - cleanup
    // meant raw SQL by hand. Permanent, no soft-delete/undo (matches how every other destructive
    // operation in this app already works - there's no auth or audit trail for any of it yet).
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> deleteSession(@PathVariable UUID sessionId) {
        assessmentService.deleteSession(sessionId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{sessionId}/responses")
    public ResponseEntity<List<QuestionResponseView>> responses(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(assessmentService.responses(sessionId));
    }

    // Phase 2 Ticket 1: a position-independent summary of what's still missing for every subject,
    // with a per-subject completion percentage - lets the frontend offer "what's left" instead of
    // marching through every template regardless.
    @GetMapping("/{sessionId}/remaining-questions")
    public ResponseEntity<RemainingItemsResponse> remainingQuestions(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(assessmentService.remainingItems(sessionId));
    }

    // FR-8.1/8.2: the named subject's actual answered path, for rendering Previous/Forward UI.
    @GetMapping("/{sessionId}/visited-templates")
    public ResponseEntity<List<VisitedTemplateResponse>> visitedTemplates(@PathVariable UUID sessionId,
                                                                             @RequestParam(required = false) UUID familyMemberId) {
        return ResponseEntity.ok(assessmentService.visitedTemplates(sessionId, familyMemberId));
    }

    // FR-8.3/8.5: read-only browsing of one previously visited template - never moves the real
    // position, never submits or modifies anything.
    @GetMapping("/{sessionId}/templates/{templateId}")
    public ResponseEntity<CurrentTemplateResponse> viewVisitedTemplate(@PathVariable UUID sessionId,
                                                                          @PathVariable UUID templateId,
                                                                          @RequestParam(required = false) UUID familyMemberId) {
        return ResponseEntity.ok(assessmentService.viewVisitedTemplate(sessionId, templateId, familyMemberId));
    }

    // FR-8.4/8.6: "go back to here" - moves the named subject's real position to templateId, the
    // only path by which editing (FR-9, via the normal /answer endpoint afterward) becomes possible.
    @PostMapping("/{sessionId}/templates/{templateId}/resume-here")
    public ResponseEntity<CurrentTemplateResponse> resumeAtTemplate(@PathVariable UUID sessionId,
                                                                       @PathVariable UUID templateId,
                                                                       @RequestParam(required = false) UUID familyMemberId) {
        return ResponseEntity.ok(assessmentService.resumeAtTemplate(sessionId, templateId, familyMemberId));
    }

    // Phase 2 Ticket 4: a draft only, from the patient's free-text/voice narrative - never
    // persisted here. Always 200, even when the local model degraded (see
    // FamilyNarrativeExtractionService) - the response body's own degraded/degradedReason fields
    // say whether it's usable.
    @PostMapping("/{sessionId}/narrative-extraction")
    public ResponseEntity<NarrativeExtractionDraft> narrativeExtraction(@PathVariable UUID sessionId,
                                                                           @Valid @RequestBody NarrativeExtractionRequest request) {
        return ResponseEntity.ok(familyNarrativeExtractionService.extract(sessionId, request.narrative()));
    }

    // Phase 2 Ticket 5: transcription is stateless with respect to the session - sessionId stays in
    // the URL only for consistency with every other assessment endpoint, the service never reads
    // it. Deliberately no `consumes` restriction: the browser's actual recorded mime type (e.g.
    // "audio/webm", possibly with a ;codecs= suffix) varies by browser, and ByteArrayHttpMessage-
    // Converter reads a raw-bytes body regardless of Content-Type - restricting consumes to a
    // specific value would reject every real recording whose header isn't that exact value. Always
    // 200, even when the local model degraded (see SpeechToTextService) - the response body's own
    // degraded/degradedReason fields say whether the transcript is usable.
    // Phase 2 Ticket 6: persists a patient-confirmed draft (whole-family narrative, Ticket 4/7, or a
    // per-template narrative box, Ticket 8) - see NarrativeConfirmationService. Always 200: a
    // partial failure (e.g. a duplicate MOTHER/FATHER role) is a normal, patient-correctable
    // business outcome reported per item in the response body, never an HTTP-level error. A retry
    // is the same call with a smaller request body containing only the previously failed items.
    @PostMapping("/{sessionId}/narrative-confirm")
    public ResponseEntity<NarrativeConfirmationResult> narrativeConfirm(@PathVariable UUID sessionId,
                                                                           @RequestBody NarrativeConfirmRequest request) {
        return ResponseEntity.ok(narrativeConfirmationService.confirm(sessionId, request));
    }

    // Phase 2 Ticket 8: the per-template "anything else about this person?" box (§7.9) - a draft
    // scoped to the given template's own live questions and the given subject only. Always 200,
    // same degrade-gracefully convention as narrative-extraction above.
    @PostMapping("/{sessionId}/templates/{templateId}/narrative-extraction")
    public ResponseEntity<TemplateNarrativeExtractionDraft> templateNarrativeExtraction(
            @PathVariable UUID sessionId, @PathVariable UUID templateId,
            @RequestParam(required = false) UUID familyMemberId,
            @Valid @RequestBody NarrativeExtractionRequest request) {
        return ResponseEntity.ok(
                familyNarrativeExtractionService.extractForTemplate(sessionId, templateId, familyMemberId, request.narrative()));
    }

    // Phase 2 Ticket 8: confirms a template-scoped draft - answers only, for one existing subject,
    // never a family member or relationship (see TemplateAnswersConfirmRequest/
    // NarrativeConfirmationService.confirmAnswersOnly). Always 200, same per-item-outcome
    // convention as narrative-confirm above.
    @PostMapping("/{sessionId}/narrative-confirm-answers")
    public ResponseEntity<NarrativeConfirmationResult> narrativeConfirmAnswers(@PathVariable UUID sessionId,
                                                                                  @RequestBody TemplateAnswersConfirmRequest request) {
        return ResponseEntity.ok(narrativeConfirmationService.confirmAnswersOnly(sessionId, request));
    }

    @PostMapping("/{sessionId}/transcribe")
    public ResponseEntity<TranscriptionResponse> transcribe(@PathVariable UUID sessionId,
                                                               @RequestBody byte[] audio,
                                                               @RequestHeader(value = "Content-Type", required = false) String contentType) {
        return ResponseEntity.ok(speechToTextService.transcribe(audio, contentType));
    }
}
