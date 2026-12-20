package com.questionnaire.questionnaire_platform.exception;

import com.questionnaire.questionnaire_platform.engine.RuleEvaluationException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), request);
    }

    @ExceptionHandler(DuplicateResourceException.class)
    public ResponseEntity<ApiError> handleDuplicate(DuplicateResourceException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    @ExceptionHandler(ResourceInUseException.class)
    public ResponseEntity<ApiError> handleInUse(ResourceInUseException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, message, request);
    }

    @ExceptionHandler(InvalidAnswerException.class)
    public ResponseEntity<ApiError> handleInvalidAnswer(InvalidAnswerException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidRelationshipException.class)
    public ResponseEntity<ApiError> handleInvalidRelationship(InvalidRelationshipException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidConfigurationException.class)
    public ResponseEntity<ApiError> handleInvalidConfiguration(InvalidConfigurationException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    // 409, not 400: the request itself (no body) is well-formed - it's current session state
    // (missing required answers) that blocks it, the same reasoning as ResourceInUseException.
    @ExceptionHandler(TemplateIncompleteException.class)
    public ResponseEntity<ApiError> handleTemplateIncomplete(TemplateIncompleteException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    @ExceptionHandler(RuleEvaluationException.class)
    public ResponseEntity<ApiError> handleRuleEvaluation(RuleEvaluationException ex, HttpServletRequest request) {
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Rule evaluation failed: " + ex.getMessage(), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Malformed request body", request);
    }

    @ExceptionHandler(InvalidPedigreeFormatException.class)
    public ResponseEntity<ApiError> handleInvalidPedigreeFormat(InvalidPedigreeFormatException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    @ExceptionHandler(PedigreeServiceUnavailableException.class)
    public ResponseEntity<ApiError> handlePedigreeServiceUnavailable(PedigreeServiceUnavailableException ex, HttpServletRequest request) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidPedigreeDocumentException.class)
    public ResponseEntity<ApiError> handleInvalidPedigreeDocument(InvalidPedigreeDocumentException ex, HttpServletRequest request) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage(), request);
    }

    @ExceptionHandler(PedigreeRenderFailedException.class)
    public ResponseEntity<ApiError> handlePedigreeRenderFailed(PedigreeRenderFailedException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_GATEWAY, ex.getMessage(), request);
    }

    // A genuinely nonexistent route (typo'd path, wrong HTTP method) is a 404, a client error -
    // without this, the catch-all below would wrongly turn it into a 500, since Spring routes an
    // unmatched path through its static-resource handler, which throws this specific exception
    // rather than anything already-mapped above. Caught separately so it keeps its correct status
    // instead of falling into the generic "something went wrong server-side" bucket.
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResourceFound(NoResourceFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "No such endpoint: " + request.getMethod() + " " + request.getRequestURI(), request);
    }

    // Error-handling gap: every exception type above was mapped to the app's own ApiError shape,
    // but anything NOT anticipated (an NPE, a DataIntegrityViolationException from a DB constraint,
    // etc.) fell through to Spring Boot's default /error handling instead - a differently-shaped
    // body than every other error this API returns. Catches whatever's left, logs the real
    // exception (with stack trace) server-side for debugging, and returns the app's own ApiError
    // shape - but never the raw exception message, which could leak internal details (a SQL
    // constraint name, a class name, a file path) to the client.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred", request);
    }

    private ResponseEntity<ApiError> build(HttpStatus status, String message, HttpServletRequest request) {
        ApiError body = ApiError.of(status.value(), status.getReasonPhrase(), message, request.getRequestURI());
        return ResponseEntity.status(status).body(body);
    }
}
