package com.pellerex.api.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Central exception handling (JV-D21 / JV-R15).
 *
 * <p>A call Spring itself cannot serve keeps the status Spring gives it: 404 for an address that
 * does not exist, 405 for a method the address does not take, 400 for a body it cannot read, 415
 * for a content type it does not take, and so on. Spring's own handling, the
 * {@link ResponseEntityExceptionHandler} this class extends, picks the status and the headers (Allow
 * on a 405), and {@link #createResponseEntity} puts its answer in the {@link ApiError} envelope.
 * Bean Validation failures become a clean 400 listing the offending fields. Everything else is a
 * fault of the app and becomes a generic 500. <strong>No stack traces or exception types ever reach
 * the client</strong>: a fault is written to the log instead, once, at error level with its
 * exception (which the Application Insights agent sends as an exception record), under the
 * request's correlation id, as the scaffold guideline asks of every template.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final String VALIDATION_FAILED = "Validation failed";
    private static final String UNEXPECTED_ERROR = "An unexpected error occurred";
    private static final String NO_SUCH_ADDRESS = "This address does not exist";

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** Spring's answer to an invalid body, replaced with the list of the offending fields. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .toList();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(apiError(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, details));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> handleConstraintViolation(ConstraintViolationException ex) {
        List<String> details = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .toList();
        return build(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, details);
    }

    /** A fault of the app: answered and logged as every other fault, in handleExceptionInternal. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        return handleExceptionInternal(ex, null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    /**
     * Every answer of this class passes here but the validation answers and the 406, none of which
     * is a fault, so a fault (5xx), whether Spring finds it or the app throws it, is logged here and
     * only here. The line holds the method and the path, never the query text, which may carry a
     * caller's values.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (statusCode.is5xxServerError()) {
            // The app serves only through Spring MVC on a servlet container, so the call is a servlet call
            HttpServletRequest call = ((ServletWebRequest) request).getRequest();
            log.error("Unhandled error on {} {}", call.getMethod(), call.getRequestURI(), ex);
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    /**
     * Spring's own answer to an address that does not exist, in plain words: Spring's own words name
     * its static resource handler, which a caller of an API has never heard of.
     */
    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(
            NoResourceFoundException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(
                ex, ProblemDetail.forStatusAndDetail(status, NO_SUCH_ADDRESS), headers, status, request);
    }

    /**
     * Spring's own answer to a method the address does not take, less the warning line Spring's own
     * writes for each such call: the request record already says 405, so the log gets no new line.
     */
    @Override
    protected ResponseEntity<Object> handleHttpRequestMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        return handleExceptionInternal(ex, null, headers, status, request);
    }

    /**
     * A 406 says the app cannot answer in any type the caller accepts, so it has no body: Spring's
     * status and headers only (Accept lists the types the app can answer in).
     */
    @Override
    protected ResponseEntity<Object> handleHttpMediaTypeNotAcceptable(
            HttpMediaTypeNotAcceptableException ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        return ResponseEntity.status(status).headers(headers).build();
    }

    /**
     * Spring's answer in the {@link ApiError} envelope, with Spring's status and headers. A mistake
     * in the call (4xx) carries Spring's one-line detail as the message, which says what was wrong
     * with the call (an app's own ResponseStatusException gives its reason there, or the status's
     * name when it gives none), never a stack trace or an exception type. A fault (5xx) carries the
     * one generic message, and so does a status Spring does not know, which only the app's own
     * code can raise and which is answered 500.
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = Objects.requireNonNullElse(
                HttpStatus.resolve(statusCode.value()), HttpStatus.INTERNAL_SERVER_ERROR);
        String message = UNEXPECTED_ERROR;
        if (status.is4xxClientError()) {
            message = body instanceof ProblemDetail problem && problem.getDetail() != null
                    ? problem.getDetail()
                    : status.getReasonPhrase();
        }
        return ResponseEntity.status(status).headers(headers).body(apiError(status, message, List.of()));
    }

    private String formatFieldError(FieldError error) {
        return error.getField() + ": " + error.getDefaultMessage();
    }

    private ResponseEntity<ApiError> build(HttpStatus status, String message, List<String> details) {
        return ResponseEntity.status(status).body(apiError(status, message, details));
    }

    private static ApiError apiError(HttpStatus status, String message, List<String> details) {
        return new ApiError(status.value(), status.getReasonPhrase(), message, details);
    }
}
