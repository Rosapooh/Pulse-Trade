package com.ome.exception;

import com.ome.sequencer.SequencerRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.NonNull;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Maps exceptions to RFC 9457 {@code application/problem+json} responses.
 *
 * <pre>
 * OrderRejectedException (VALIDATION)   → 400  + errors[]
 * OrderRejectedException (RISK)         → 422  + errors[]
 * Bad JSON / bean validation / params   → 400  + errors[]
 * Bad credentials                       → 401
 * Order / instrument not found          → 404
 * Order not cancellable                 → 409
 * SequencerRejected QUEUE_FULL          → 503  + Retry-After
 * SequencerRejected SHUT_DOWN, timeout  → 503
 * Database unavailable                  → 503  + Retry-After
 * Spring MVC errors (404 path, 405...)  → their standard status (via the base class)
 * anything else                         → 500  (details logged, not leaked)
 * </pre>
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ---------------------------------------------------------------- domain

    @ExceptionHandler(OrderRejectedException.class)
    public ResponseEntity<ProblemDetail> orderRejected(OrderRejectedException ex) {
        boolean risk = ex.stage() == OrderRejectedException.Stage.RISK;
        HttpStatus status = risk ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.BAD_REQUEST;
        ProblemDetail body = problem(status, "Order rejected",
                risk ? "Order breaches a risk limit" : "Order request is invalid");
        body.setProperty("stage", ex.stage());
        body.setProperty("errors", ex.errors());
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(DepositRejectedException.class)
    public ResponseEntity<ProblemDetail> depositRejected(DepositRejectedException ex) {
        ProblemDetail body = problem(HttpStatus.BAD_REQUEST, "Deposit rejected", ex.getMessage());
        body.setProperty("errors", ex.errors());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(RegistrationRejectedException.class)
    public ResponseEntity<ProblemDetail> registrationRejected(RegistrationRejectedException ex) {
        HttpStatus status = ex.conflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        ProblemDetail body = problem(status, "Sign-up rejected", ex.getMessage());
        body.setProperty("errors", ex.errors());
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ProblemDetail> tooManyRequests(TooManyRequestsException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "300")
                .body(problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests", ex.getMessage()));
    }

    @ExceptionHandler(InstrumentNotFoundException.class)
    public ResponseEntity<ProblemDetail> instrumentNotFound(InstrumentNotFoundException ex) {
        return respond(HttpStatus.NOT_FOUND, "Instrument not found", ex.getMessage());
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<ProblemDetail> orderNotFound(OrderNotFoundException ex) {
        return respond(HttpStatus.NOT_FOUND, "Order not found", ex.getMessage());
    }

    @ExceptionHandler(OrderNotCancellableException.class)
    public ResponseEntity<ProblemDetail> notCancellable(OrderNotCancellableException ex) {
        ProblemDetail body = problem(HttpStatus.CONFLICT, "Order not cancellable", ex.getMessage());
        body.setProperty("orderStatus", ex.status());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    @ExceptionHandler(SequencerRejectedException.class)
    public ResponseEntity<ProblemDetail> sequencerRejected(SequencerRejectedException ex) {
        return switch (ex.reason()) {
            case UNKNOWN_SYMBOL -> respond(HttpStatus.NOT_FOUND, "Instrument not found",
                    "Unknown instrument: " + ex.symbol());
            case QUEUE_FULL -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, "1")
                    .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "Engine busy",
                            "Too many pending orders for " + ex.symbol() + "; retry shortly"));
            case SHUT_DOWN -> respond(HttpStatus.SERVICE_UNAVAILABLE, "Engine unavailable",
                    "The matching engine is shutting down");
        };
    }

    @ExceptionHandler(EngineTimeoutException.class)
    public ResponseEntity<ProblemDetail> engineTimeout(EngineTimeoutException ex) {
        return respond(HttpStatus.SERVICE_UNAVAILABLE, "Engine timeout",
                ex.getMessage() + ". Check the order's status before retrying.");
    }

    /**
     * The database is unavailable. For order entry this usually comes from the journal write,
     * which happens before the engine is touched, so the order was not placed and can be retried.
     */
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> dataAccess(DataAccessException ex) {
        log.error("Database error", ex);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "2")
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "Storage unavailable",
                        "The request could not be stored; it was not applied. Retry shortly."));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> authentication(AuthenticationException ex) {
        return respond(HttpStatus.UNAUTHORIZED, "Authentication failed", "Invalid username or password");
    }

    /** Futures from the sequencer wrap the real cause; unwrap and handle that instead. */
    @ExceptionHandler({CompletionException.class, ExecutionException.class})
    public ResponseEntity<ProblemDetail> wrapped(Exception ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        if (cause instanceof OrderRejectedException e) return orderRejected(e);
        if (cause instanceof SequencerRejectedException e) return sequencerRejected(e);
        if (cause instanceof InstrumentNotFoundException e) return instrumentNotFound(e);
        return unexpected(cause instanceof Exception e ? e : ex);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> unexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return respond(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error", "An unexpected error occurred");
    }

    // ---------------------------------------------------------------- request format (overrides)

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(@NonNull MethodArgumentNotValidException ex,
            @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {
        List<ValidationError> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> new ValidationError(fe.getField(), ErrorCode.INVALID_FORMAT, fe.getDefaultMessage()))
                .toList();
        return badFormat("Request has invalid fields", errors);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(@NonNull HandlerMethodValidationException ex,
            @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {
        List<ValidationError> errors = ex.getParameterValidationResults().stream()
                .flatMap(r -> r.getResolvableErrors().stream().map(err -> new ValidationError(
                        r.getMethodParameter().getParameterName(), ErrorCode.INVALID_FORMAT, err.getDefaultMessage())))
                .toList();
        return badFormat("Request parameters are invalid", errors);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(@NonNull HttpMessageNotReadableException ex,
            @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {
        return badFormat("Request body is malformed or has a value of the wrong type",
                List.of(new ValidationError("body", ErrorCode.INVALID_FORMAT, "Malformed request body")));
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(@NonNull TypeMismatchException ex,
            @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {
        String name = ex.getPropertyName() == null ? "parameter" : ex.getPropertyName();
        return badFormat("Request parameter has the wrong type",
                List.of(new ValidationError(name, ErrorCode.INVALID_FORMAT, "Invalid value for " + name)));
    }

    // ---------------------------------------------------------------- helpers

    private static ResponseEntity<Object> badFormat(String detail, List<ValidationError> errors) {
        ProblemDetail body = problem(HttpStatus.BAD_REQUEST, "Invalid request", detail);
        body.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(body);
    }

    private static ResponseEntity<ProblemDetail> respond(HttpStatus status, String title, String detail) {
        return ResponseEntity.status(status).body(problem(status, title, detail));
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        return pd;
    }
}
