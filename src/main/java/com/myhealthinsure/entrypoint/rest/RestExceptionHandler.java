package com.myhealthinsure.entrypoint.rest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import com.myhealthinsure.entrypoint.rest.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Translates failures into HTTP responses; the only place that chooses status codes. */
@ConditionalOnWebApplication
@RestControllerAdvice
public class RestExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(RestExceptionHandler.class);

    /** Malformed JSON, a missing body or an unknown field: the body failed validation. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> unreadableBody(HttpMessageNotReadableException e) {
        return ResponseEntity.unprocessableContent()
                .body(new ErrorResponse("Invalid request body: " + rootMessage(e)));
    }

    /** Spring MVC's own errors (405, 415, 404...) keep their status. */
    @ExceptionHandler(ErrorResponseException.class)
    public ResponseEntity<ErrorResponse> frameworkError(ErrorResponseException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(new ErrorResponse(e.getBody().getDetail()));
    }

    /** Last-resort boundary: logged with the stack trace, then reported to the caller. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> unhandled(Exception e, HttpServletRequest request) {
        log.atError().setCause(e).addKeyValue("path", request.getRequestURI()).log("Unhandled error");
        String detail = "Internal Cognitive Engine Crash: %s - %s"
                .formatted(e.getClass().getSimpleName(), e.getMessage());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new ErrorResponse(detail));
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage();
    }
}
