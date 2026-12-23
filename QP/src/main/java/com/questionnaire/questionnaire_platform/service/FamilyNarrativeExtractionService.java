package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.DraftFamilyMember;
import com.questionnaire.questionnaire_platform.dto.DraftStructuredAnswer;
import com.questionnaire.questionnaire_platform.dto.NarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.dto.TemplateNarrativeExtractionDraft;
import com.questionnaire.questionnaire_platform.entity.FamilyMember;
import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import com.questionnaire.questionnaire_platform.entity.Question;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.QuestionnaireSession;
import com.questionnaire.questionnaire_platform.entity.RelationshipType;
import com.questionnaire.questionnaire_platform.entity.Template;
import com.questionnaire.questionnaire_platform.exception.ResourceNotFoundException;
import com.questionnaire.questionnaire_platform.repository.QuestionRepository;
import com.questionnaire.questionnaire_platform.repository.QuestionnaireSessionRepository;
import com.questionnaire.questionnaire_platform.repository.TemplateRepository;
import com.questionnaire.questionnaire_platform.util.JsonColumnMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SpecificToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeType;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// Phase 2 Ticket 4: calls a local Ollama instance (qwen2.5:7b, schema-constrained generation) to
// turn the patient's own free-text/voice narrative into a draft - family members, relationships,
// clinical facts - without ever writing to the database. Nothing here persists anything; a later
// confirmation step (not part of this ticket) is what turns a patient-confirmed draft into real
// family members/answers. Deliberately does NOT reuse PedigreeDiagramService's throw-on-failure
// convention: an unreachable/misbehaving local model must land the patient back on the ordinary
// guided questionnaire, not an error page, so every failure mode here degrades the returned draft
// instead of throwing (see docs/superpowers/specs/2026-11-12-pedigree-first-intake-design.md §6).
@Service
public class FamilyNarrativeExtractionService {

    private static final Logger log = LoggerFactory.getLogger(FamilyNarrativeExtractionService.class);

    // Sub-field value types a free-text extraction can safely guess without resolving a real
    // entity reference (no FAMILY_MEMBER_SELECT/FAMILY_MEMBER_MULTI_SELECT/GROUP_LIST) - see
    // isSimpleListShape.
    private static final Set<String> SIMPLE_LIST_SUBFIELD_TYPES = Set.of("TEXT", "NUMBER", "DATE", "DROPDOWN");

    private final QuestionnaireSessionRepository sessionRepository;
    private final QuestionRepository questionRepository;
    private final TemplateRepository templateRepository;
    private final FamilyMemberService familyMemberService;
    private final AssessmentService assessmentService;
    private final JsonColumnMapper jsonColumnMapper;
    private final ObjectMapper objectMapper;
    // Tool name the model is forced to call via toolChoice - never seen by the patient, just an
    // internal label for the one tool this service ever offers Bedrock.
    private static final String BEDROCK_EXTRACTION_TOOL_NAME = "record_extraction";

    private final String provider;
    private final String baseUrl;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final BedrockRuntimeClient bedrockRuntimeClient;
    private final String bedrockModelId;
    private final String geminiBaseUrl;
    private final String geminiApiKey;
    private final String geminiModel;
    private final Duration geminiTimeout;

    public FamilyNarrativeExtractionService(
            QuestionnaireSessionRepository sessionRepository,
            QuestionRepository questionRepository,
            TemplateRepository templateRepository,
            FamilyMemberService familyMemberService,
            AssessmentService assessmentService,
            JsonColumnMapper jsonColumnMapper,
            ObjectMapper objectMapper,
            BedrockRuntimeClient bedrockRuntimeClient,
            @Value("${ai.extraction.provider}") String provider,
            @Value("${ai.extraction.ollama.base-url}") String baseUrl,
            @Value("${ai.extraction.ollama.model}") String model,
            @Value("${ai.extraction.ollama.timeout-ms}") long timeoutMs,
            @Value("${ai.extraction.bedrock.model-id}") String bedrockModelId,
            @Value("${ai.extraction.gemini.base-url}") String geminiBaseUrl,
            @Value("${ai.extraction.gemini.api-key}") String geminiApiKey,
            @Value("${ai.extraction.gemini.model}") String geminiModel,
            @Value("${ai.extraction.gemini.timeout-ms}") long geminiTimeoutMs) {
        this.sessionRepository = sessionRepository;
        this.questionRepository = questionRepository;
        this.templateRepository = templateRepository;
        this.familyMemberService = familyMemberService;
        this.assessmentService = assessmentService;
        this.jsonColumnMapper = jsonColumnMapper;
        this.objectMapper = objectMapper;
        this.bedrockRuntimeClient = bedrockRuntimeClient;
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.model = model;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
        this.bedrockModelId = bedrockModelId;
        this.geminiBaseUrl = geminiBaseUrl;
        this.geminiApiKey = geminiApiKey;
        this.geminiModel = geminiModel;
        this.geminiTimeout = Duration.ofMillis(geminiTimeoutMs);
    }

    public NarrativeExtractionDraft extract(UUID sessionId, String narrative) {
        if (!sessionRepository.existsById(sessionId)) {
            throw new ResourceNotFoundException("Session " + sessionId + " not found");
        }

        // Grounded the same way extractForTemplate() is: the model is only ever offered the real,
        // currently-applicable field names for each scope (never a free-text answerKey guess), and
        // proband facts are kept strictly separate from family-member facts because the two scopes
        // don't share the same applicable templates (AssessmentService.applicableTemplatesInOrder) -
        // e.g. Pregnancy Outcome only ever applies to a family member, never the proband.
        List<Question> probandFields = flatCandidateFields(false);
        List<Question> familyMemberFields = flatCandidateFields(true);
        List<Question> probandListFields = listStructuredCandidateFields(false);
        List<Question> familyMemberListFields = listStructuredCandidateFields(true);

        String prompt = buildSystemInstructions(probandFields, familyMemberFields, probandListFields, familyMemberListFields)
                + "\n\nPatient narrative:\n" + narrative;
        JsonNode schema = buildResponseSchema(probandFields, familyMemberFields, probandListFields, familyMemberListFields);

        String envelopeBody;
        try {
            envelopeBody = callModel(prompt, schema);
        } catch (ModelCallFailure e) {
            return degraded(e.getMessage());
        }

        RawDraft raw;
        try {
            JsonNode envelope = objectMapper.readTree(envelopeBody);
            raw = objectMapper.readValue(envelope.path("response").asString(), RawDraft.class);
        } catch (RuntimeException e) {
            // Deliberately broad: a schema-constrained local model can still return text that
            // doesn't parse (an empty/truncated response, a format Ollama didn't actually
            // constrain) - any such failure degrades the draft, it never propagates as a 500.
            log.warn("Could not parse the local extraction model's output", e);
            return degraded("The local extraction model's output could not be understood.");
        }

        Set<String> probandAllowedFlat = answerKeySet(probandFields);
        Set<String> probandAllowedList = answerKeySet(probandListFields);
        Set<String> familyAllowedFlat = answerKeySet(familyMemberFields);
        Set<String> familyAllowedList = answerKeySet(familyMemberListFields);

        List<DraftStructuredAnswer> probandAnswers = new ArrayList<>();
        probandAnswers.addAll(wrapAnswers(raw.probandAnswers(), probandAllowedFlat));
        probandAnswers.addAll(wrapStructuredListAnswers(raw.probandStructuredListAnswers(), probandAllowedList));

        List<DraftFamilyMember> familyMembers = resolveFamilyMembers(
                Objects.requireNonNullElse(raw.familyMembers(), List.of()), familyAllowedFlat, familyAllowedList);

        Set<String> capturedWords = new HashSet<>();
        for (DraftStructuredAnswer answer : probandAnswers) {
            collectCapturedWords(capturedWords, answer.value());
        }
        for (DraftFamilyMember member : familyMembers) {
            addWords(capturedWords, member.label());
            for (DraftStructuredAnswer answer : member.structuredAnswers()) {
                collectCapturedWords(capturedWords, answer.value());
            }
        }

        return new NarrativeExtractionDraft(
                probandAnswers,
                familyMembers,
                dropFragmentsAlreadyCaptured(Objects.requireNonNullElse(raw.unmatchedFragments(), List.of()), capturedWords),
                false,
                null);
    }

    // The proband and a family member don't share the same applicable templates (e.g. Parents/
    // Siblings/Partners/Children/Extended Family are proband-only; Pregnancy Outcome is family-
    // member-only), so each scope gets its own candidate list via the same resolution the guided
    // flow itself already uses. STRUCTURED questions are excluded here for the same reason
    // extractForTemplate excludes them - this flat string schema can't represent their real shape -
    // except the simple list-shape ones handled separately by listStructuredCandidateFields.
    private List<Question> flatCandidateFields(boolean forFamilyMember) {
        List<Question> result = new ArrayList<>();
        for (Template template : assessmentService.applicableTemplatesInOrder(forFamilyMember)) {
            for (Question question : questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(template.getId())) {
                if (question.getType() != QuestionType.STRUCTURED) {
                    result.add(question);
                }
            }
        }
        return result;
    }

    // A STRUCTURED question whose own writer (DiseaseAnswerWriter, MutationAnswerWriter) just needs
    // a flat JSON array of objects with known field names - no family-member UUID to resolve - is
    // safe to offer the model as a repeatable fact, unlike an "object"-shape STRUCTURED question
    // (twinship, adoption, pregnancy_outcome, gender_transition, assisted_reproduction) that
    // references another family member by id, which stays unsupported here.
    private List<Question> listStructuredCandidateFields(boolean forFamilyMember) {
        List<Question> result = new ArrayList<>();
        for (Template template : assessmentService.applicableTemplatesInOrder(forFamilyMember)) {
            for (Question question : questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(template.getId())) {
                if (question.getType() == QuestionType.STRUCTURED && isSimpleListShape(question)) {
                    result.add(question);
                }
            }
        }
        return result;
    }

    private boolean isSimpleListShape(Question question) {
        JsonNode fieldConfig = jsonColumnMapper.read(question.getFieldConfig());
        if (fieldConfig == null || !"list".equals(fieldConfig.path("shape").asString(null))) {
            return false;
        }
        List<SubField> fields = subFieldsOf(question);
        if (fields.isEmpty()) {
            return false;
        }
        for (SubField field : fields) {
            if (!SIMPLE_LIST_SUBFIELD_TYPES.contains(field.type())) {
                return false;
            }
        }
        return true;
    }

    private Set<String> answerKeySet(List<Question> questions) {
        return questions.stream().map(Question::getAnswerKey).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private NarrativeExtractionDraft degraded(String reason) {
        return new NarrativeExtractionDraft(List.of(), List.of(), List.of(), true, reason);
    }

    // Phase 2 Ticket 8: the per-template "anything else about this person?" box (§7.9) - narrower
    // than the whole-family narrative above. The subject and the candidate fields are both already
    // known from context (the current template's own live Question rows), so there's no
    // entity/relationship ambiguity to resolve - only "which of these specific fields does this
    // text fill in, and what doesn't belong to any of them (or to this person at all)."
    public TemplateNarrativeExtractionDraft extractForTemplate(UUID sessionId, UUID templateId, UUID familyMemberId, String narrative) {
        QuestionnaireSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Session " + sessionId + " not found"));
        if (!templateRepository.existsById(templateId)) {
            throw new ResourceNotFoundException("Template " + templateId + " not found");
        }

        // STRUCTURED questions are excluded: this extraction's response schema can only ever
        // produce a flat string value (see buildTemplateResponseSchema), and a STRUCTURED answer's
        // writer (DiseaseAnswerWriter and friends) expects a real nested shape, not text - offering
        // one as a candidate field would only ever produce a guaranteed, unfixable failure at
        // confirm time, not a patient-correctable one.
        List<Question> candidates = questionRepository.findAllByTemplateIdOrderByDisplayOrderAsc(templateId).stream()
                .filter(q -> q.getType() != QuestionType.STRUCTURED)
                .toList();
        if (candidates.isEmpty()) {
            return new TemplateNarrativeExtractionDraft(
                    List.of(), narrative == null || narrative.isBlank() ? List.of() : List.of(narrative), false, null);
        }

        String subjectLabel = subjectLabel(session, familyMemberId);
        String prompt = buildTemplateSystemInstructions(subjectLabel, candidates)
                + "\n\nNote about " + subjectLabel + ":\n" + narrative;

        String envelopeBody;
        try {
            envelopeBody = callModel(prompt, buildTemplateResponseSchema(candidates));
        } catch (ModelCallFailure e) {
            return degradedTemplateDraft(e.getMessage());
        }

        RawTemplateDraft raw;
        try {
            JsonNode envelope = objectMapper.readTree(envelopeBody);
            raw = objectMapper.readValue(envelope.path("response").asString(), RawTemplateDraft.class);
        } catch (RuntimeException e) {
            log.warn("Could not parse the local extraction model's output", e);
            return degradedTemplateDraft("The local extraction model's output could not be understood.");
        }

        Set<String> candidateAnswerKeys = candidates.stream().map(Question::getAnswerKey).collect(Collectors.toSet());
        List<DraftStructuredAnswer> answers = Objects.requireNonNullElse(raw.answers(), List.<RawStructuredAnswer>of()).stream()
                // Defensive: the schema restricts answerKey to an enum of candidateAnswerKeys, but
                // Ollama's own schema-to-grammar conversion doesn't always hold a constraint exactly
                // (see buildResponseSchema's own comment) - a field outside what was offered is
                // dropped rather than risked against a question it was never scoped to.
                .filter(a -> candidateAnswerKeys.contains(a.answerKey()))
                // The model's own response schema requires every answer object to carry a "value"
                // string, so a field it isn't actually told anything about by the narrative often
                // comes back with value "" rather than being left out of the array entirely - that
                // placeholder must never reach the patient as if it were a real extracted fact.
                .filter(a -> a.value() != null && !a.value().isBlank())
                .map(a -> new DraftStructuredAnswer(a.answerKey(), coerceValue(a.answerKey(), a.value())))
                .toList();

        Set<String> capturedWords = new HashSet<>();
        for (DraftStructuredAnswer answer : answers) {
            collectCapturedWords(capturedWords, answer.value());
        }

        return new TemplateNarrativeExtractionDraft(
                answers,
                dropFragmentsAlreadyCaptured(Objects.requireNonNullElse(raw.outOfScopeFragments(), List.of()), capturedWords),
                false,
                null);
    }

    private TemplateNarrativeExtractionDraft degradedTemplateDraft(String reason) {
        return new TemplateNarrativeExtractionDraft(List.of(), List.of(), true, reason);
    }

    private String subjectLabel(QuestionnaireSession session, UUID familyMemberId) {
        if (familyMemberId == null) {
            return "the patient filling out this form";
        }
        FamilyMember member = familyMemberService.findFamilyMemberOrThrow(session.getId(), familyMemberId);
        String fullName = ((member.getFirstName() == null ? "" : member.getFirstName()) + " "
                + (member.getLastName() == null ? "" : member.getLastName())).trim();
        return fullName.isEmpty() ? "this family member" : fullName;
    }

    // Dispatches to whichever provider ai.extraction.provider names. Every branch returns the
    // same shape every caller already expects - a JSON envelope with the generated text under a
    // "response" key - so extract()/extractForTemplate() never need to know which provider ran:
    // callOllama's envelope is exactly Ollama's own /api/generate response body, and
    // callBedrock/callGemini each build an equivalent one-field envelope around whatever their
    // own provider returned.
    private String callModel(String prompt, JsonNode responseSchema) {
        if ("bedrock".equalsIgnoreCase(provider)) {
            return callBedrock(prompt, responseSchema);
        }
        if ("gemini".equalsIgnoreCase(provider)) {
            return callGemini(prompt, responseSchema);
        }
        return callOllama(prompt, responseSchema);
    }

    private String callOllama(String prompt, JsonNode responseSchema) {
        ObjectNode requestBody = objectMapper.createObjectNode();
        requestBody.put("model", model);
        requestBody.put("prompt", prompt);
        requestBody.put("stream", false);
        requestBody.set("format", responseSchema);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/generate"))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            // Distinct from the catch below: a connection failure means the model is unreachable,
            // but a timeout means it IS running, just slower than this configured budget - telling
            // a patient "not reachable" when the real issue is "still thinking" points them at the
            // wrong next step (checking Ollama is running, when the actual fix is a longer timeout
            // or a smaller/faster model).
            log.warn("Local narrative-extraction model call timed out after {}", timeout, e);
            throw new ModelCallFailure("The local extraction model took too long to respond.");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Local narrative-extraction model call failed", e);
            throw new ModelCallFailure("The local extraction model is not reachable.");
        }

        if (response.statusCode() != 200) {
            log.warn("Local narrative-extraction model returned HTTP {}", response.statusCode());
            throw new ModelCallFailure("The local extraction model returned an unexpected response.");
        }

        return response.body();
    }

    // Google's Generative Language API (a free API key from aistudio.google.com, not Vertex AI -
    // no GCP project/billing needed) - its own schema-constrained-output knob is
    // generationConfig.responseSchema/responseMimeType, analogous to Ollama's "format" field, so
    // responseSchema is reused as-is, just run through toGeminiSchema first (see its own comment).
    // Unlike Ollama/Bedrock, this is a hosted provider with its own API key and free-tier rate
    // limit - callers see that as a 429, handled as its own distinct failure message below rather
    // than folded into the generic "unexpected response" case.
    // Google's free-tier models have been observed returning 503 "currently experiencing high
    // demand" under real conditions (confirmed directly against the real API, twice, while building
    // this integration) - its own error message calls these spikes "usually temporary", so a
    // couple of short, immediate retries resolves most of them without ever surfacing a failure to
    // the patient at all. 429 (quota/rate-limit) is deliberately NOT retried here - that's a budget
    // being exhausted, not a transient server hiccup, and retrying immediately would only burn
    // through it faster.
    private static final int GEMINI_MAX_ATTEMPTS = 3;
    private static final List<Duration> GEMINI_RETRY_BACKOFF = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2));

    private HttpResponse<String> sendGeminiRequest(HttpRequest request) {
        for (int attempt = 1; attempt <= GEMINI_MAX_ATTEMPTS; attempt++) {
            HttpResponse<String> response;
            try {
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (HttpTimeoutException e) {
                log.warn("Gemini narrative-extraction model call timed out after {}", geminiTimeout, e);
                throw new ModelCallFailure("The Gemini extraction model took too long to respond.");
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.warn("Gemini narrative-extraction model call failed", e);
                throw new ModelCallFailure("The Gemini extraction model is not reachable.");
            }
            if (response.statusCode() != 503 || attempt == GEMINI_MAX_ATTEMPTS) {
                return response;
            }
            log.warn("Gemini narrative-extraction model overloaded (HTTP 503), retrying (attempt {}/{})",
                    attempt, GEMINI_MAX_ATTEMPTS);
            sleepUninterruptibly(GEMINI_RETRY_BACKOFF.get(attempt - 1));
        }
        throw new IllegalStateException("unreachable");
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String callGemini(String prompt, JsonNode responseSchema) {
        if (geminiApiKey == null || geminiApiKey.isBlank()) {
            throw new ModelCallFailure(
                    "Gemini extraction is selected (ai.extraction.provider=gemini) but no API key is configured - "
                            + "set GEMINI_API_KEY (get one free at https://aistudio.google.com/apikey).");
        }

        ObjectNode partNode = objectMapper.createObjectNode();
        partNode.put("text", prompt);
        ObjectNode contentNode = objectMapper.createObjectNode();
        contentNode.put("role", "user");
        contentNode.set("parts", objectMapper.createArrayNode().add(partNode));

        ObjectNode generationConfig = objectMapper.createObjectNode();
        generationConfig.put("responseMimeType", "application/json");
        generationConfig.set("responseSchema", toGeminiSchema(responseSchema));

        ObjectNode requestBody = objectMapper.createObjectNode();
        requestBody.set("contents", objectMapper.createArrayNode().add(contentNode));
        requestBody.set("generationConfig", generationConfig);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(geminiBaseUrl + "/v1beta/models/" + geminiModel + ":generateContent"))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", geminiApiKey)
                .timeout(geminiTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = sendGeminiRequest(request);

        if (response.statusCode() == 429) {
            log.warn("Gemini narrative-extraction model rate-limited (HTTP 429): {}", response.body());
            throw new ModelCallFailure("The Gemini extraction model is rate-limited - please wait and try again.");
        }
        if (response.statusCode() == 503) {
            log.warn("Gemini narrative-extraction model still overloaded after retrying (HTTP 503): {}", response.body());
            throw new ModelCallFailure(
                    "The Gemini extraction model is temporarily overloaded (Google's free tier) - please try again shortly.");
        }
        if (response.statusCode() != 200) {
            log.warn("Gemini narrative-extraction model returned HTTP {}: {}", response.statusCode(), response.body());
            throw new ModelCallFailure("The Gemini extraction model returned an unexpected response.");
        }

        JsonNode body;
        try {
            body = objectMapper.readTree(response.body());
        } catch (RuntimeException e) {
            log.warn("Gemini narrative-extraction response body was not valid JSON", e);
            throw new ModelCallFailure("The Gemini extraction model returned an unexpected response.");
        }

        JsonNode candidates = body.path("candidates");
        JsonNode textNode = candidates.isArray() && !candidates.isEmpty()
                ? candidates.get(0).path("content").path("parts").path(0).path("text")
                : objectMapper.nullNode();
        if (textNode.getNodeType() != JsonNodeType.STRING) {
            // A blocked (SAFETY/RECITATION) or truncated (MAX_TOKENS) candidate carries no usable
            // text at all - logged so the actual reason is visible, never guessed at in the
            // message a patient sees.
            String finishReason = candidates.isArray() && !candidates.isEmpty()
                    ? candidates.get(0).path("finishReason").asString("UNKNOWN") : "UNKNOWN";
            log.warn("Gemini narrative-extraction response contained no usable text (finishReason={})", finishReason);
            throw new ModelCallFailure("The Gemini extraction model returned no usable output.");
        }

        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("response", textNode.asString());
        return envelope.toString();
    }

    // Gemini's responseSchema shares buildResponseSchema()'s own conservative JSON-Schema-like
    // shape (type/properties/items/required/enum - see buildResponseSchema's own comment), but its
    // "type" values are the protobuf Schema enum's names, which are uppercase (OBJECT, STRING,
    // ARRAY, BOOLEAN...) rather than the lowercase JSON Schema convention used everywhere else in
    // this file. Confirmed against a real call to the real API (2026-12-23, gemini-3.5-flash-lite)
    // - the uppercased schema was accepted and the model's output matched it exactly.
    private JsonNode toGeminiSchema(JsonNode node) {
        if (node == null || node.isNull()) {
            return objectMapper.nullNode();
        }
        if (node.getNodeType() == JsonNodeType.OBJECT) {
            ObjectNode result = objectMapper.createObjectNode();
            node.properties().forEach(entry -> {
                if ("type".equals(entry.getKey()) && entry.getValue().getNodeType() == JsonNodeType.STRING) {
                    result.put("type", entry.getValue().asString().toUpperCase(Locale.ENGLISH));
                } else {
                    result.set(entry.getKey(), toGeminiSchema(entry.getValue()));
                }
            });
            return result;
        }
        if (node.getNodeType() == JsonNodeType.ARRAY) {
            ArrayNode result = objectMapper.createArrayNode();
            node.forEach(child -> result.add(toGeminiSchema(child)));
            return result;
        }
        return node;
    }

    // Bedrock has no "format"/grammar-constrained generation knob the way Ollama does, so the
    // response schema is offered instead as the input schema of a single tool, with toolChoice
    // forcing that exact tool - the model has no path that doesn't produce schema-shaped JSON.
    // responseSchema/raw draft parsing (readTree + RawDraft/RawTemplateDraft deserialization)
    // downstream of callModel() stays byte-for-byte the same regardless of provider, since this
    // wraps the tool call's input Document back into the same one-field envelope Ollama returns.
    private String callBedrock(String prompt, JsonNode responseSchema) {
        ToolSpecification toolSpec = ToolSpecification.builder()
                .name(BEDROCK_EXTRACTION_TOOL_NAME)
                .description("Records the structured extraction result for the patient narrative.")
                .inputSchema(ToolInputSchema.builder().json(jsonNodeToDocument(responseSchema)).build())
                .build();

        ConverseRequest request = ConverseRequest.builder()
                .modelId(bedrockModelId)
                .messages(Message.builder()
                        .role(ConversationRole.USER)
                        .content(ContentBlock.builder().text(prompt).build())
                        .build())
                .toolConfig(ToolConfiguration.builder()
                        .tools(Tool.builder().toolSpec(toolSpec).build())
                        .toolChoice(ToolChoice.builder()
                                .tool(SpecificToolChoice.builder().name(BEDROCK_EXTRACTION_TOOL_NAME).build())
                                .build())
                        .build())
                .build();

        ConverseResponse response;
        try {
            response = bedrockRuntimeClient.converse(request);
        } catch (ApiCallTimeoutException e) {
            // Same "unreachable vs. still thinking" distinction callOllama's catches draw - a
            // hosted call can still time out under cold-start or throttling.
            log.warn("Bedrock narrative-extraction model call timed out after {}", timeout, e);
            throw new ModelCallFailure("The Bedrock extraction model took too long to respond.");
        } catch (SdkException e) {
            log.warn("Bedrock narrative-extraction model call failed", e);
            throw new ModelCallFailure("The Bedrock extraction model is not reachable.");
        }

        Document toolInput = response.output().message().content().stream()
                .map(ContentBlock::toolUse)
                .filter(Objects::nonNull)
                .map(ToolUseBlock::input)
                .findFirst()
                .orElseThrow(() -> {
                    log.warn("Bedrock narrative-extraction response contained no tool call");
                    return new ModelCallFailure("The Bedrock extraction model returned an unexpected response.");
                });

        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("response", documentToJsonNode(toolInput).toString());
        return envelope.toString();
    }

    // Bedrock's tool-input-schema parameter is a Document, not a Jackson JsonNode - these two
    // walk a tree of either shape into the other, recursing into objects/arrays and bottoming out
    // at the same handful of JSON primitive types both representations share.
    private Document jsonNodeToDocument(JsonNode node) {
        if (node == null || node.isNull()) {
            return Document.fromNull();
        }
        return switch (node.getNodeType()) {
            case OBJECT -> {
                Map<String, Document> fields = new java.util.LinkedHashMap<>();
                node.properties().forEach(entry -> fields.put(entry.getKey(), jsonNodeToDocument(entry.getValue())));
                yield Document.fromMap(fields);
            }
            case ARRAY -> {
                List<Document> items = new ArrayList<>();
                node.forEach(child -> items.add(jsonNodeToDocument(child)));
                yield Document.fromList(items);
            }
            case STRING -> Document.fromString(node.asString());
            case BOOLEAN -> Document.fromBoolean(node.asBoolean());
            case NUMBER -> Document.fromNumber(new BigDecimal(node.asString()));
            default -> Document.fromNull();
        };
    }

    private JsonNode documentToJsonNode(Document document) {
        if (document == null || document.isNull()) {
            return objectMapper.nullNode();
        }
        if (document.isMap()) {
            ObjectNode node = objectMapper.createObjectNode();
            document.asMap().forEach((key, value) -> node.set(key, documentToJsonNode(value)));
            return node;
        }
        if (document.isList()) {
            ArrayNode node = objectMapper.createArrayNode();
            document.asList().forEach(value -> node.add(documentToJsonNode(value)));
            return node;
        }
        if (document.isString()) {
            return objectMapper.getNodeFactory().stringNode(document.asString());
        }
        if (document.isNumber()) {
            return objectMapper.getNodeFactory().numberNode(new BigDecimal(document.asNumber().stringValue()));
        }
        if (document.isBoolean()) {
            return objectMapper.getNodeFactory().booleanNode(document.asBoolean());
        }
        return objectMapper.nullNode();
    }

    // Internal signal only - always caught right where callModel() is invoked, never propagates.
    private static final class ModelCallFailure extends RuntimeException {
        ModelCallFailure(String message) {
            super(message);
        }
    }

    // Assigns each drafted person a stable "fm-<n>" key in output order, then translates the
    // model's own 1-based scopeItemRef position (a digit string, or "" for "relative to the
    // proband") into the referenced person's assigned itemRef. Only a backward reference (to a
    // family member already listed earlier) resolves - a forward/self/out-of-range/non-numeric
    // reference falls back to null (proband-scoped) rather than failing the whole draft.
    private List<DraftFamilyMember> resolveFamilyMembers(
            List<RawFamilyMember> rawMembers, Set<String> allowedFlatKeys, Set<String> allowedListKeys) {
        List<String> itemRefs = new ArrayList<>();
        for (int i = 0; i < rawMembers.size(); i++) {
            itemRefs.add("fm-" + (i + 1));
        }

        List<DraftFamilyMember> result = new ArrayList<>();
        for (int i = 0; i < rawMembers.size(); i++) {
            RawFamilyMember raw = rawMembers.get(i);
            List<DraftStructuredAnswer> structuredAnswers = new ArrayList<>();
            structuredAnswers.addAll(wrapAnswers(raw.structuredAnswers(), allowedFlatKeys));
            structuredAnswers.addAll(wrapStructuredListAnswers(raw.structuredListAnswers(), allowedListKeys));
            result.add(new DraftFamilyMember(
                    itemRefs.get(i),
                    raw.label(),
                    raw.relationshipType(),
                    raw.maternalPaternalSide(),
                    resolveScopeItemRef(raw.scopeItemRef(), i, itemRefs),
                    raw.deceased(),
                    blankToNull(normalizePartialDate(raw.deceasedDateTime())),
                    blankToNull(raw.causeOfDeath()),
                    structuredAnswers));
        }
        return result;
    }

    private String resolveScopeItemRef(String rawRef, int currentIndex, List<String> itemRefs) {
        if (rawRef == null || rawRef.isBlank()) {
            return null;
        }
        try {
            int index = Integer.parseInt(rawRef.trim()) - 1;
            if (index >= 0 && index < currentIndex) {
                return itemRefs.get(index);
            }
        } catch (NumberFormatException ignored) {
            // Not a position the model was asked to produce - treat as proband-scoped.
        }
        return null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }

    private static final Pattern YEAR_ONLY = Pattern.compile("^(\\d{4})$");
    private static final Pattern YEAR_AND_MONTH = Pattern.compile("^(\\d{4}-\\d{2})$");
    private static final Pattern LEADING_NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    // The model's own narrative-dictated phrasing for a full date is never ISO ("25 July 2005",
    // "July 25, 2005"), since nothing in the prompt asks for ISO specifically - confirmed failing
    // outright against AnswerValidator.parseDate (strict LocalDateTime.parse) before this list
    // existed. No slash-separated formats (dd/MM vs MM/dd) are included deliberately: that notation
    // is genuinely ambiguous (e.g. "01/02/2005") and guessing wrong would silently store the wrong
    // date, worse than leaving it as a patient-correctable failure.
    private static final List<DateTimeFormatter> NATURAL_LANGUAGE_DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH));

    // A narrative often states only a year ("died in 2015") or a year and month, never a full
    // date - but AnswerValidator.parseDate requires a complete ISO date-time (LocalDateTime.parse),
    // so that fact would otherwise fail to save at confirm time while everything else about the
    // same person succeeds (easy to miss in a list of mostly-"Saved" badges). Defaulting to
    // January 1st / the 1st of that month, midnight, keeps the one fact the patient did state
    // instead of silently losing it - a string that already looks like a full date/date-time, or
    // that doesn't match any recognized shape, passes through unchanged for AnswerValidator to
    // accept or reject as it already does.
    private static String normalizePartialDate(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        Matcher yearOnly = YEAR_ONLY.matcher(trimmed);
        if (yearOnly.matches()) {
            return trimmed + "-01-01T00:00:00";
        }
        Matcher yearAndMonth = YEAR_AND_MONTH.matcher(trimmed);
        if (yearAndMonth.matches()) {
            return trimmed + "-01T00:00:00";
        }
        for (DateTimeFormatter formatter : NATURAL_LANGUAGE_DATE_FORMATS) {
            try {
                LocalDate parsed = LocalDate.parse(trimmed, formatter);
                // Explicit format rather than LocalDateTime.toString(), which omits ":00" seconds
                // at midnight - kept identical in shape to the year-only/year-and-month results
                // above, both of which AnswerValidator.parseDate already accepts either way.
                return parsed.atStartOfDay().format(ISO_DATE_TIME_AT_MIDNIGHT);
            } catch (DateTimeParseException e) {
                // Not this shape - try the next one.
            }
        }
        return raw;
    }

    private static final DateTimeFormatter ISO_DATE_TIME_AT_MIDNIGHT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH);

    // RawStructuredAnswer.value is always a plain String (buildResponseSchema's own conservative
    // choice - Ollama's schema-to-grammar conversion doesn't tolerate a oneOf/nullable "could be a
    // string, a number, or a boolean" value type). Confirmation (NarrativeConfirmationService,
    // Ticket 6) replays this value through the same AnswerValidator/answerKey-driven writers a
    // manually-typed answer goes through, and those require the value's actual JSON node type to
    // match the question's own type (a NUMBER question rejects a string "35" outright) - so a
    // string value is coerced here, once, to the type its own question actually expects, using the
    // one piece of context the model itself never had (the real Question row). A question this
    // app has no record of (a stale/hallucinated answerKey), or a value that still doesn't fit once
    // coerced (CHECKBOX/STRUCTURED's shapes aren't representable by this flat string schema at
    // all), is deliberately left as-is - confirmation will report it as a patient-correctable
    // per-item failure (§7.2) rather than this method silently discarding or inventing data.
    private List<DraftStructuredAnswer> wrapAnswers(List<RawStructuredAnswer> raw, Set<String> allowedAnswerKeys) {
        return Objects.requireNonNullElse(raw, List.<RawStructuredAnswer>of()).stream()
                // Defensive, same as extractForTemplate's own filter: the schema restricts
                // answerKey to an enum of allowedAnswerKeys, but Ollama's schema-to-grammar
                // conversion doesn't always hold a constraint exactly - a field outside this
                // scope's own candidates is dropped rather than risked against the wrong person.
                .filter(a -> allowedAnswerKeys.contains(a.answerKey()))
                // Same placeholder-value guard as extractForTemplate's own filter - a candidate
                // field the narrative never actually touches often comes back as value "" rather
                // than being omitted, and that must not surface as an extracted answer.
                .filter(a -> a.value() != null && !a.value().isBlank())
                .map(a -> new DraftStructuredAnswer(a.answerKey(), coerceValue(a.answerKey(), a.value())))
                .toList();
    }

    // A repeatable fact (diseases, genetic_findings) can't share wrapAnswers' flat string-value
    // schema (buildResponseSchema uses a separate top-level array for these, since Ollama's schema
    // subset has no oneOf to express "string OR array-of-objects" on one property) - reconstructed
    // here into the exact shape DiseaseAnswerWriter/MutationAnswerWriter's own parseEntries expects,
    // using the question's own fieldConfig to know which sub-field names are real. An entry with no
    // stated sub-field at all is dropped rather than submitted as an empty object, and an answerKey
    // with zero valid entries is skipped entirely rather than emitted as "[]" - submitting an empty
    // array would full-array-replace (and so silently wipe) anything already recorded for a person
    // this narrative is re-run against.
    private List<DraftStructuredAnswer> wrapStructuredListAnswers(List<RawStructuredListAnswer> raw, Set<String> allowedAnswerKeys) {
        List<DraftStructuredAnswer> result = new ArrayList<>();
        for (RawStructuredListAnswer rawAnswer : Objects.requireNonNullElse(raw, List.<RawStructuredListAnswer>of())) {
            if (rawAnswer.answerKey() == null || !allowedAnswerKeys.contains(rawAnswer.answerKey())) {
                continue;
            }
            Question question = questionRepository.findByAnswerKey(rawAnswer.answerKey()).orElse(null);
            if (question == null) {
                continue;
            }
            ArrayNode entriesArray = objectMapper.createArrayNode();
            for (Map<String, String> rawEntry : Objects.requireNonNullElse(rawAnswer.entries(), List.<Map<String, String>>of())) {
                ObjectNode entryNode = buildEntryNode(question, rawEntry);
                if (!entryNode.isEmpty()) {
                    entriesArray.add(entryNode);
                }
            }
            if (!entriesArray.isEmpty()) {
                result.add(new DraftStructuredAnswer(rawAnswer.answerKey(), entriesArray));
            }
        }
        return result;
    }

    private ObjectNode buildEntryNode(Question question, Map<String, String> rawEntry) {
        ObjectNode entryNode = objectMapper.createObjectNode();
        if (rawEntry == null) {
            return entryNode;
        }
        for (SubField field : subFieldsOf(question)) {
            String rawValue = rawEntry.get(field.name());
            if (rawValue == null || rawValue.isBlank()) {
                continue;
            }
            if ("NUMBER".equals(field.type())) {
                try {
                    entryNode.put(field.name(), Double.parseDouble(rawValue.trim()));
                    continue;
                } catch (NumberFormatException ignored) {
                    // Fall through and store it as text - AnswerValidator/the writer will reject it
                    // at confirm time the same way a manually-typed non-numeric value would.
                }
            }
            entryNode.put(field.name(), rawValue);
        }
        return entryNode;
    }

    private record SubField(String name, String type) {
    }

    private List<SubField> subFieldsOf(Question question) {
        JsonNode fieldConfig = jsonColumnMapper.read(question.getFieldConfig());
        if (fieldConfig == null) {
            return List.of();
        }
        JsonNode fields = fieldConfig.path("fields");
        if (fields.getNodeType() != JsonNodeType.ARRAY) {
            return List.of();
        }
        List<SubField> result = new ArrayList<>();
        for (JsonNode field : fields) {
            String name = field.path("name").asString(null);
            String type = field.path("type").asString(null);
            if (name != null && type != null) {
                result.add(new SubField(name, type));
            }
        }
        return result;
    }

    // NarrativeConfirmationService's own confirm/retry path (Ticket 6/8) never re-extracts - it
    // replays an already-drafted value exactly as the patient's browser still holds it, whether
    // that's the model's original string or one the patient edited by hand. coerceValue only ever
    // runs here, at draft-build time, so a value that still doesn't fit its question's real type
    // when first drafted (reported "Failed" to the patient) would keep failing identically on every
    // retry forever, even after this method itself is fixed to handle it - this package-visible
    // entry point lets confirmation re-run the exact same coercion on every retry (and on the very
    // first confirm too), not only on the narrative's original extraction. A value that already
    // coerced to a real type (not a JSON string) on an earlier successful call is passed through
    // unchanged - it has nothing left for a string-oriented coercion to do.
    JsonNode coerceValueIfString(String answerKey, JsonNode value) {
        if (value == null || value.getNodeType() != JsonNodeType.STRING) {
            return value;
        }
        return coerceValue(answerKey, value.asString());
    }

    private JsonNode coerceValue(String answerKey, String rawValue) {
        JsonNode asText = objectMapper.valueToTree(rawValue);
        Question question = questionRepository.findByAnswerKey(answerKey).orElse(null);
        if (question == null || rawValue == null) {
            return asText;
        }

        if (question.getType() == QuestionType.NUMBER) {
            // The model often answers a NUMBER question with a unit attached ("20 years", "5 kg")
            // rather than a bare digit string - Double.parseDouble rejects that outright (it
            // requires the ENTIRE trimmed string to be numeric), so the leading numeric run is
            // pulled out first. A value with no leading number at all ("a couple") still falls
            // through to asText unchanged, same as before.
            Matcher leadingNumber = LEADING_NUMBER.matcher(rawValue.trim());
            if (leadingNumber.find()) {
                try {
                    return objectMapper.valueToTree(Double.parseDouble(leadingNumber.group()));
                } catch (NumberFormatException e) {
                    return asText;
                }
            }
            return asText;
        }

        if (question.getType() == QuestionType.DATE) {
            return objectMapper.valueToTree(normalizePartialDate(rawValue));
        }

        if (question.getType() == QuestionType.RADIO || question.getType() == QuestionType.DROPDOWN) {
            String trimmed = rawValue.trim();
            JsonNode options = jsonColumnMapper.read(question.getOptions());
            if (options != null && options.getNodeType() == JsonNodeType.ARRAY) {
                if (trimmed.equalsIgnoreCase("true") || trimmed.equalsIgnoreCase("false")) {
                    boolean parsed = Boolean.parseBoolean(trimmed);
                    for (JsonNode option : options) {
                        JsonNode optionValue = option.path("value");
                        if (optionValue.getNodeType() == JsonNodeType.BOOLEAN && optionValue.asBoolean() == parsed) {
                            return optionValue;
                        }
                    }
                }
                // The model is never told the real option values (just the question text), so its
                // guess ("female") rarely matches the stored value ("FEMALE") literally - reuse the
                // same label/value/substring matcher CHECKBOX already relies on below, rather than
                // leaving every RADIO/DROPDOWN answer as a raw string AnswerValidator will reject.
                JsonNode matched = matchOption(options, trimmed);
                if (matched != null) {
                    return matched;
                }
            }
        }

        // CHECKBOX requires a JSON array, never a bare string (AnswerValidator.
        // validateMultipleAllowedValues) - a comma/semicolon-separated phrase like "white, hispanic"
        // is split and each piece matched against the question's own option labels/values. Only
        // returned once EVERY piece matches something real - a partial match is as likely to be a
        // genuine miss as a real answer, and guessing which pieces to keep risks silently dropping
        // a fact the patient did state.
        if (question.getType() == QuestionType.CHECKBOX) {
            JsonNode options = jsonColumnMapper.read(question.getOptions());
            if (options != null && options.getNodeType() == JsonNodeType.ARRAY) {
                String[] pieces = rawValue.split("[,;/]| and ");
                ArrayNode matched = objectMapper.createArrayNode();
                boolean allMatched = pieces.length > 0;
                for (String piece : pieces) {
                    String trimmedPiece = piece.trim();
                    if (trimmedPiece.isEmpty()) {
                        continue;
                    }
                    JsonNode matchedValue = matchOption(options, trimmedPiece);
                    if (matchedValue == null) {
                        allMatched = false;
                        break;
                    }
                    matched.add(matchedValue);
                }
                if (allMatched && !matched.isEmpty()) {
                    return matched;
                }
            }
        }

        return asText;
    }

    // Tried as an exact match first (text equals the option's own label or string value), falling
    // back to a substring match only when no option matched exactly. The fallback exists because a
    // real model's extracted phrase is often a shorter paraphrase of the option's full label - e.g.
    // "Hispanic" for the real option "Hispanic or Latino", or "Black" for "Black or African
    // American" (both confirmed against the real local model, 2026-12-11) - never an exact string.
    // Exact-first keeps that fallback from ever shadowing a real, more specific option.
    private JsonNode matchOption(JsonNode options, String text) {
        // An empty string is a substring of every label, so without this guard the fallback loop
        // below would "match" the first option whenever text is blank - a latent trap now that
        // callers filter out blank-valued answers earlier, but still worth closing here directly.
        if (text.isBlank()) {
            return null;
        }
        for (JsonNode option : options) {
            String label = option.path("label").asString(null);
            JsonNode optionValue = option.path("value");
            if (text.equalsIgnoreCase(label)
                    || (optionValue.getNodeType() == JsonNodeType.STRING && text.equalsIgnoreCase(optionValue.asString()))) {
                return optionValue;
            }
        }
        for (JsonNode option : options) {
            String label = option.path("label").asString(null);
            if (label != null && (label.toLowerCase().contains(text.toLowerCase())
                    || text.toLowerCase().contains(label.toLowerCase()))) {
                return option.path("value");
            }
        }
        // Last-resort tier, tried only once neither exact nor substring matched anything - a small,
        // known set of notation/vocabulary gaps between how a patient narrative phrases a fact and
        // how a specific option set encodes it, confirmed against real seed data:
        // - blood_type's own options are "A+"/"A-"/... (never spelled-out "positive"/"negative"),
        //   so normalizing both sides to words first lets "AB positive" reach "AB+".
        // - gender_identity's own options are Man/Woman/Nonbinary (a social-identity vocabulary),
        //   while a narrative about this fact often uses clinical-sex terms instead ("Female"/
        //   "Male") - the synonym map bridges only this specific, common pair.
        // Checked last so it can never shadow a real option that already matched literally.
        // Exact equality only, deliberately not a substring check like the tier above - these two
        // normalizations are meant to turn an equivalent phrase into the IDENTICAL canonical form
        // ("woman"/"woman", "ab positive"/"ab positive"), and a substring check here would wrongly
        // match "Man" against normalized "Woman" (which literally contains "man").
        String normalizedText = SEX_GENDER_SYNONYMS.getOrDefault(text.toLowerCase(), text.toLowerCase());
        String normalizedTextNotation = normalizeSignNotation(normalizedText);
        for (JsonNode option : options) {
            String label = option.path("label").asString(null);
            if (label != null && normalizeSignNotation(label.toLowerCase()).equals(normalizedTextNotation)) {
                return option.path("value");
            }
        }
        return null;
    }

    private static final Map<String, String> SEX_GENDER_SYNONYMS = Map.of(
            "female", "woman",
            "male", "man");

    // "AB+"/"A-" -> "ab positive"/"a negative", so a spelled-out narrative value ("AB positive")
    // can be compared against a symbol-coded option label on equal footing. A label/text with no
    // trailing sign is returned unchanged.
    private static String normalizeSignNotation(String lowercaseText) {
        if (lowercaseText.endsWith("+")) {
            return lowercaseText.substring(0, lowercaseText.length() - 1).trim() + " positive";
        }
        if (lowercaseText.endsWith("-")) {
            return lowercaseText.substring(0, lowercaseText.length() - 1).trim() + " negative";
        }
        return lowercaseText;
    }

    // A handful of grammatical filler words ignored when deciding whether an unmatched/out-of-scope
    // fragment was actually fully captured elsewhere (see dropFragmentsAlreadyCaptured) - "name" is
    // included since it's the word the fragment uses to describe the fact itself ("my name is..."),
    // never part of the extracted value.
    private static final Set<String> FRAGMENT_FILLER_WORDS = Set.of(
            "a", "am", "an", "and", "are", "as", "at", "be", "been", "by", "for", "from",
            "has", "have", "he", "her", "hers", "him", "his", "i", "in", "is", "it",
            "its", "me", "my", "name", "named", "of", "on", "or", "our", "she", "that",
            "the", "their", "them", "they", "this", "to", "was", "we", "were", "with",
            "you", "your");

    // A fragment is dropped once at least this fraction of its own non-filler words also appear
    // among the words of what was actually extracted. Not 1.0: a multi-select/list answer is stored
    // as coded values (e.g. race ["WHITE","ASIAN"]), which never contain every descriptive word the
    // narrative used to arrive at them (e.g. "mixed", "biracial") - requiring every word to match
    // left genuinely-captured fragments like "I am Asian and white mixed" permanently flagged as
    // unmatched, since "mixed" itself never appears in any extracted value. A majority threshold
    // still keeps a fragment that's mostly about a fact nothing captured (e.g. only a name matched
    // out of a whole sentence about a diagnosis), which is the case worth flagging to the patient.
    private static final double FRAGMENT_CAPTURE_THRESHOLD = 0.6;

    // The system prompts (buildSystemInstructions rule 13, buildTemplateSystemInstructions rule 4)
    // already tell the model never to flag a fragment it also captured as a real answer, but a
    // small local model doesn't always hold to that - e.g. "my name is Safiya Khan" ends up both
    // correctly split into first_name/last_name AND listed whole as unmatched. Relying on the
    // prompt alone would leave that duplicate visible to the patient, so it's enforced here too.
    private List<String> dropFragmentsAlreadyCaptured(List<String> fragments, Set<String> capturedWords) {
        if (fragments.isEmpty() || capturedWords.isEmpty()) {
            return fragments;
        }
        List<String> result = new ArrayList<>();
        for (String fragment : fragments) {
            if (!isMostlyCapturedElsewhere(fragment, capturedWords)) {
                result.add(fragment);
            }
        }
        return result;
    }

    private boolean isMostlyCapturedElsewhere(String fragment, Set<String> capturedWords) {
        int contentWordCount = 0;
        int capturedWordCount = 0;
        for (String word : fragment.toLowerCase().split("[^a-z0-9]+")) {
            if (word.isBlank() || FRAGMENT_FILLER_WORDS.contains(word)) {
                continue;
            }
            contentWordCount++;
            if (capturedWords.contains(word)) {
                capturedWordCount++;
            }
        }
        return contentWordCount > 0 && (double) capturedWordCount / contentWordCount >= FRAGMENT_CAPTURE_THRESHOLD;
    }

    // Walks a value already wrapped onto a DraftStructuredAnswer (a plain string, or a structured
    // list's array-of-objects shape) collecting every word it contains, so dropFragmentsAlreadyCaptured
    // can check a fragment against everything that ended up in the draft, not just flat string
    // answers - JsonNode's own iterator yields element values for an array and property values for
    // an object, so recursing into whatever isn't a string handles both shapes with the same code.
    private void collectCapturedWords(Set<String> words, JsonNode value) {
        if (value == null) {
            return;
        }
        if (value.isString()) {
            addWords(words, value.asString());
        } else {
            for (JsonNode child : value) {
                collectCapturedWords(words, child);
            }
        }
    }

    private static void addWords(Set<String> words, String text) {
        if (text == null) {
            return;
        }
        for (String word : text.toLowerCase().split("[^a-z0-9]+")) {
            if (!word.isBlank()) {
                words.add(word);
            }
        }
    }

    // No longer a precomputed static string: the candidate field lists come from live, currently-
    // applicable Question rows (per-scope, via flatCandidateFields/listStructuredCandidateFields),
    // the same grounding extractForTemplate already does for a single template's own fields.
    private String buildSystemInstructions(List<Question> probandFields, List<Question> familyMemberFields,
                                            List<Question> probandListFields, List<Question> familyMemberListFields) {
        String relationshipTypes = Arrays.stream(RelationshipType.values())
                .map(Enum::name)
                .collect(Collectors.joining(", "));
        String sides = Arrays.stream(MaternalPaternalSideType.values())
                .map(Enum::name)
                .collect(Collectors.joining(", "));

        StringBuilder prompt = new StringBuilder("""
                You are extracting structured family-history facts from a patient's own narrative about \
                their family, for a genetic-counseling intake form. Follow these rules exactly:
                1. Only extract relatives the patient explicitly mentions - never infer or invent a \
                relative who isn't named or described.
                2. For each relative's relationshipType, use exactly one of: %s.
                3. For maternalPaternalSide, use exactly one of: %s. Use "UNKNOWN" if the narrative \
                doesn't say.
                4. List family members in the order you introduce them. If a relative is described \
                relative to another relative you already listed (e.g. "her mother" after describing a \
                sister), set scopeItemRef to that earlier relative's 1-based position in this same list, \
                as a string (e.g. "1"). If the relative is described relative to the patient directly, \
                set scopeItemRef to "".
                5. Whenever a reference is ambiguous - you cannot tell who it refers to, or what \
                relationship it implies - do not guess. Add the exact phrase to unmatchedFragments \
                instead, and omit it from familyMembers.
                6. Never invent a detail (age, disease, date) that isn't stated in the narrative.
                7. A fact stated about the patient (the proband) themself goes in probandAnswers or \
                probandStructuredListAnswers, using only the field names listed below under "Fields \
                about the patient" - never a field name from a different section below. A fact about a \
                relative goes in that relative's own structuredAnswers or structuredListAnswers, using \
                only the field names listed below under "Fields about a relative" - never about a \
                different relative, and never a field name reserved for the patient.
                8. A field listing allowed answers in parentheses only accepts those exact words \
                (comma-separated for one that accepts several) - never a synonym, a yes/no judgement, \
                or any other word.
                9. If a sentence or fact doesn't match any field listed below for the right person, add \
                the exact phrase to unmatchedFragments instead of guessing a field.
                10. Leave deceasedDateTime, causeOfDeath and scopeItemRef as "" (empty string), never \
                null, when not applicable or unknown.
                11. Match relationshipType to the right generation, not just a loose keyword in the \
                sentence. A relative described as the patient's own "brother"/"sister" is BROTHER/SISTER \
                with scopeItemRef "" (relative to the patient) - never SON/DAUGHTER, which mean the \
                patient's own child. Likewise "my mother's brother" is UNCLE scoped to the mother, not \
                BROTHER scoped to the patient.
                12. A repeatable fact (probandStructuredListAnswers, or structuredListAnswers on a \
                family member) can have more than one entry - one entry per occurrence (e.g. one entry \
                per diagnosed condition). Only fill in a sub-field an entry's own description actually \
                states; leave the rest out of that entry.
                13. probandAnswers and a family member's own structuredAnswers must only contain a \
                field the narrative actually states a value for. Never add an entry for a field just \
                because it's listed below as available - if nothing is said about it, leave it out of \
                the array entirely rather than including it with an empty or guessed value.
                """.formatted(relationshipTypes, sides));

        prompt.append("\nFields about the patient (probandAnswers):\n").append(fieldListText(probandFields)).append('\n');
        if (!probandListFields.isEmpty()) {
            prompt.append("\nRepeatable facts about the patient (probandStructuredListAnswers):\n")
                    .append(structuredListFieldText(probandListFields)).append('\n');
        }
        prompt.append("\nFields about a relative (structuredAnswers on familyMembers):\n")
                .append(fieldListText(familyMemberFields)).append('\n');
        if (!familyMemberListFields.isEmpty()) {
            prompt.append("\nRepeatable facts about a relative (structuredListAnswers on familyMembers):\n")
                    .append(structuredListFieldText(familyMemberListFields)).append('\n');
        }

        prompt.append("""

                Examples:
                - "My brother Sam is alive." -> relationshipType BROTHER, scopeItemRef ""
                - "My son Sam is alive." -> relationshipType SON, scopeItemRef ""
                - "My mother's brother Sam" (mother listed first, at position 1) -> relationshipType \
                UNCLE, scopeItemRef "1"
                Respond with only the JSON object - no prose.
                """);
        return prompt.toString();
    }

    private String fieldListText(List<Question> fields) {
        if (fields.isEmpty()) {
            return "(none)";
        }
        return fields.stream()
                .map(q -> "- " + q.getAnswerKey() + ": \"" + q.getText() + "\"" + optionsHint(q))
                .collect(Collectors.joining("\n"));
    }

    private String structuredListFieldText(List<Question> listFields) {
        return listFields.stream()
                .map(q -> "- " + q.getAnswerKey() + ": \"" + q.getText() + "\" - repeatable, each entry may have: "
                        + subFieldDescriptionText(q))
                .collect(Collectors.joining("\n"));
    }

    private String subFieldDescriptionText(Question question) {
        JsonNode fieldConfig = jsonColumnMapper.read(question.getFieldConfig());
        JsonNode fieldsNode = fieldConfig == null ? null : fieldConfig.path("fields");
        if (fieldsNode == null || fieldsNode.getNodeType() != JsonNodeType.ARRAY) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (JsonNode field : fieldsNode) {
            String name = field.path("name").asString(null);
            if (name == null) {
                continue;
            }
            String label = field.path("label").asString(name);
            boolean required = field.path("required").asBoolean(false);
            parts.add(name + " (\"" + label + "\"" + (required ? ", required" : "") + ")");
        }
        return String.join(", ", parts);
    }

    private String buildTemplateSystemInstructions(String subjectLabel, List<Question> candidates) {
        String fields = candidates.stream()
                .map(q -> "- " + q.getAnswerKey() + ": \"" + q.getText() + "\"" + optionsHint(q))
                .collect(Collectors.joining("\n"));
        return """
                You are extracting information from a free-text note about %s, to fill in specific \
                fields on a form. Follow these rules exactly:
                1. The ONLY fields you may fill in are listed below, by their exact field name:
                %s
                2. Only extract a fact that is explicitly stated about %s - never about anyone else, \
                and never invent a value that isn't stated.
                3. If a sentence or fact refers to a different person, or doesn't match any field \
                listed above, add the exact phrase to outOfScopeFragments instead of guessing a field.
                4. Never add a phrase to outOfScopeFragments if you already captured that same fact \
                in answers above - a fact is either captured or flagged, never both.
                5. answerKey must be exactly one of the field names listed above - never invent one.
                6. A field listing allowed answers in parentheses only accepts those exact words \
                (comma-separated for one that accepts several) - never a synonym, a yes/no judgement, \
                or any other word. If a stated fact fits more than one field's own allowed answers, \
                use the field whose allowed answers it actually matches, not a different field whose \
                question text merely sounds similar.
                7. Only include a field in answers if the note actually states a value for it. Never \
                add an entry for a field just because it's listed above as available - if the note \
                doesn't say, leave that field out of answers entirely rather than guessing or using an \
                empty value.
                Respond with only the JSON object - no prose.
                """.formatted(subjectLabel, fields, subjectLabel);
    }

    // RADIO/DROPDOWN/CHECKBOX fields have a closed set of real stored values the model has no other
    // way of knowing - without this, "Is this person living or deceased?" (options Living/Deceased)
    // reads to the model like a yes/no question and gets answered "No", which matches neither option
    // and is unfixable even by coerceValue's own matchOption fallback. Spelling out the real labels
    // here lets the model answer with them directly, and also lets it see that a fact like "female"
    // belongs on sex_assigned_at_birth (options include Female) rather than gender_identity (options
    // are Man/Woman/Nonbinary/Unknown - no "Female" among them).
    private String optionsHint(Question question) {
        QuestionType type = question.getType();
        if (type != QuestionType.RADIO && type != QuestionType.DROPDOWN && type != QuestionType.CHECKBOX) {
            return "";
        }
        JsonNode options = jsonColumnMapper.read(question.getOptions());
        if (options == null || options.getNodeType() != JsonNodeType.ARRAY) {
            return "";
        }
        List<String> labels = new ArrayList<>();
        for (JsonNode option : options) {
            String label = option.path("label").asString(null);
            if (label != null) {
                labels.add(label);
            }
        }
        if (labels.isEmpty()) {
            return "";
        }
        String verb = type == QuestionType.CHECKBOX ? "any that apply from" : "exactly one of";
        return " (answer with " + verb + ": " + String.join(", ", labels) + ")";
    }

    // Same flat string-value schema as buildResponseSchema, scoped to just this template's own
    // candidate answerKeys via an enum (same mechanism as RelationshipType there) - the model can
    // only ever name a field that actually exists on this template.
    private JsonNode buildTemplateResponseSchema(List<Question> candidates) {
        String[] answerKeys = candidates.stream().map(Question::getAnswerKey).toArray(String[]::new);

        ObjectNode answerProps = objectMapper.createObjectNode();
        answerProps.set("answerKey", enumSchema(answerKeys));
        answerProps.set("value", stringSchema());

        ObjectNode answerSchema = objectMapper.createObjectNode();
        answerSchema.put("type", "object");
        answerSchema.set("properties", answerProps);
        answerSchema.set("required", arrayOfStrings("answerKey", "value"));

        ObjectNode rootProps = objectMapper.createObjectNode();
        rootProps.set("answers", arraySchema(answerSchema));
        rootProps.set("outOfScopeFragments", arraySchema(stringSchema()));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        root.set("properties", rootProps);
        root.set("required", arrayOfStrings("answers", "outOfScopeFragments"));
        return root;
    }

    // Kept to a conservative JSON Schema subset (no nullable/oneOf, no prefixItems, no $ref) -
    // Ollama's schema-to-grammar conversion silently ignores unsupported keywords rather than
    // erroring, so "not applicable" is modeled as an empty string, never a nullable type.
    // probandAnswers/structuredAnswers' own answerKey is now enum-constrained to each scope's real,
    // currently-applicable field names (mirroring buildTemplateResponseSchema) - previously a bare
    // unconstrained string, which was the root cause of extracted facts never landing in a real DB
    // field. A repeatable fact (diseases, genetic_findings) can't share that flat schema (its value
    // is an array of objects, not a string), so it gets its own top-level array property instead,
    // included only when this scope actually has a list-shape candidate field.
    private JsonNode buildResponseSchema(List<Question> probandFields, List<Question> familyMemberFields,
                                          List<Question> probandListFields, List<Question> familyMemberListFields) {
        Set<String> probandFlatKeys = answerKeySet(probandFields);
        Set<String> familyFlatKeys = answerKeySet(familyMemberFields);
        Set<String> probandListKeys = answerKeySet(probandListFields);
        Set<String> familyListKeys = answerKeySet(familyMemberListFields);
        Set<String> probandEntryFieldNames = unionSubFieldNames(probandListFields);
        Set<String> familyEntryFieldNames = unionSubFieldNames(familyMemberListFields);

        ObjectNode familyMemberProps = objectMapper.createObjectNode();
        familyMemberProps.set("label", stringSchema());
        familyMemberProps.set("relationshipType", enumSchema(RelationshipType.values()));
        familyMemberProps.set("maternalPaternalSide", enumSchema(MaternalPaternalSideType.values()));
        familyMemberProps.set("scopeItemRef", stringSchema());
        familyMemberProps.set("deceased", booleanSchema());
        familyMemberProps.set("deceasedDateTime", stringSchema());
        familyMemberProps.set("causeOfDeath", stringSchema());
        familyMemberProps.set("structuredAnswers", structuredAnswerArraySchema(familyFlatKeys));

        List<String> familyMemberRequired = new ArrayList<>(List.of(
                "label", "relationshipType", "maternalPaternalSide", "scopeItemRef",
                "deceased", "deceasedDateTime", "causeOfDeath", "structuredAnswers"));
        if (!familyListKeys.isEmpty() && !familyEntryFieldNames.isEmpty()) {
            familyMemberProps.set("structuredListAnswers", structuredListAnswerArraySchema(familyListKeys, familyEntryFieldNames));
            familyMemberRequired.add("structuredListAnswers");
        }

        ObjectNode familyMemberSchema = objectMapper.createObjectNode();
        familyMemberSchema.put("type", "object");
        familyMemberSchema.set("properties", familyMemberProps);
        familyMemberSchema.set("required", arrayOfStrings(familyMemberRequired.toArray(String[]::new)));

        ObjectNode familyMembersArraySchema = objectMapper.createObjectNode();
        familyMembersArraySchema.put("type", "array");
        familyMembersArraySchema.set("items", familyMemberSchema);

        ObjectNode rootProps = objectMapper.createObjectNode();
        rootProps.set("probandAnswers", structuredAnswerArraySchema(probandFlatKeys));
        List<String> rootRequired = new ArrayList<>(List.of("probandAnswers", "familyMembers", "unmatchedFragments"));
        if (!probandListKeys.isEmpty() && !probandEntryFieldNames.isEmpty()) {
            rootProps.set("probandStructuredListAnswers", structuredListAnswerArraySchema(probandListKeys, probandEntryFieldNames));
            rootRequired.add("probandStructuredListAnswers");
        }
        rootProps.set("familyMembers", familyMembersArraySchema);
        rootProps.set("unmatchedFragments", arraySchema(stringSchema()));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        root.set("properties", rootProps);
        root.set("required", arrayOfStrings(rootRequired.toArray(String[]::new)));
        return root;
    }

    private Set<String> unionSubFieldNames(List<Question> listFields) {
        Set<String> names = new LinkedHashSet<>();
        for (Question question : listFields) {
            for (SubField field : subFieldsOf(question)) {
                names.add(field.name());
            }
        }
        return names;
    }

    private ObjectNode structuredAnswerArraySchema(Set<String> allowedAnswerKeys) {
        ObjectNode props = objectMapper.createObjectNode();
        props.set("answerKey", enumSchema(nonEmpty(allowedAnswerKeys)));
        props.set("value", stringSchema());

        ObjectNode itemSchema = objectMapper.createObjectNode();
        itemSchema.put("type", "object");
        itemSchema.set("properties", props);
        itemSchema.set("required", arrayOfStrings("answerKey", "value"));

        return arraySchema(itemSchema);
    }

    // A repeatable fact's value is an array of entries, each a flat object whose own possible
    // property names are the union of every candidate list-shape question's own sub-field names
    // (computed from fieldConfig, not hardcoded) - the Java side (buildEntryNode) then picks out
    // only the sub-fields that actually belong to the answerKey the model chose.
    private ObjectNode structuredListAnswerArraySchema(Set<String> allowedAnswerKeys, Set<String> entryFieldNames) {
        ObjectNode itemProps = objectMapper.createObjectNode();
        itemProps.set("answerKey", enumSchema(nonEmpty(allowedAnswerKeys)));
        itemProps.set("entries", arraySchema(objectSchemaWithStringProps(entryFieldNames)));

        ObjectNode itemSchema = objectMapper.createObjectNode();
        itemSchema.put("type", "object");
        itemSchema.set("properties", itemProps);
        itemSchema.set("required", arrayOfStrings("answerKey", "entries"));

        return arraySchema(itemSchema);
    }

    private ObjectNode objectSchemaWithStringProps(Set<String> propertyNames) {
        ObjectNode props = objectMapper.createObjectNode();
        for (String name : propertyNames) {
            props.set(name, stringSchema());
        }
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "object");
        node.set("properties", props);
        return node;
    }

    // Guards against an empty enum (never satisfiable, and risks confusing Ollama's grammar
    // builder) in the unlikely event a scope has no real candidate fields at all - the placeholder
    // key can never match a real answerKey, so the model simply has nothing it can usefully fill in.
    private String[] nonEmpty(Set<String> keys) {
        return keys.isEmpty() ? new String[] {"__no_field_available__"} : keys.toArray(String[]::new);
    }

    private ObjectNode arraySchema(JsonNode itemSchema) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "array");
        node.set("items", itemSchema);
        return node;
    }

    private ObjectNode stringSchema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        return node;
    }

    private ObjectNode booleanSchema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "boolean");
        return node;
    }

    private ObjectNode enumSchema(Enum<?>[] values) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        ArrayNode enumValues = objectMapper.createArrayNode();
        for (Enum<?> value : values) {
            enumValues.add(value.name());
        }
        node.set("enum", enumValues);
        return node;
    }

    private ObjectNode enumSchema(String[] values) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        ArrayNode enumValues = objectMapper.createArrayNode();
        for (String value : values) {
            enumValues.add(value);
        }
        node.set("enum", enumValues);
        return node;
    }

    private ArrayNode arrayOfStrings(String... values) {
        ArrayNode node = objectMapper.createArrayNode();
        for (String value : values) {
            node.add(value);
        }
        return node;
    }

    // The model's raw output shape - no itemRef (assigned by this service afterward); structured
    // answer values are plain strings here (a conservative schema choice, see buildResponseSchema)
    // and get wrapped into JsonNode only once they're copied onto the public DraftStructuredAnswer.
    private record RawStructuredAnswer(String answerKey, String value) {
    }

    // A repeatable fact's raw entries: each a map of sub-field name -> stated value (NUMBER
    // sub-fields included, as a numeric string) - buildEntryNode converts it into the question's own
    // real shape, keeping only the sub-field names that actually belong to its answerKey.
    private record RawStructuredListAnswer(String answerKey, List<Map<String, String>> entries) {
    }

    private record RawFamilyMember(
            String label,
            RelationshipType relationshipType,
            MaternalPaternalSideType maternalPaternalSide,
            String scopeItemRef,
            Boolean deceased,
            String deceasedDateTime,
            String causeOfDeath,
            List<RawStructuredAnswer> structuredAnswers,
            List<RawStructuredListAnswer> structuredListAnswers) {
    }

    private record RawDraft(
            List<RawStructuredAnswer> probandAnswers,
            List<RawStructuredListAnswer> probandStructuredListAnswers,
            List<RawFamilyMember> familyMembers,
            List<String> unmatchedFragments) {
    }

    private record RawTemplateDraft(List<RawStructuredAnswer> answers, List<String> outOfScopeFragments) {
    }
}
