package com.sporty.jackpot.http;

import com.sporty.jackpot.api.model.ApiError;
import com.sporty.jackpot.kafka.PublicationFailed;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/** Converts validation, pending processing and broker failures into distinct retry instructions. */
@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            ConstraintViolationException.class, HandlerMethodValidationException.class})
    ResponseEntity<ApiError> invalidBet() {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST",
                "Submit nonblank IDs and a positive numeric stake with at most two fractional digits."));
    }

    @ExceptionHandler(BetController.UnexpectedInput.class)
    ResponseEntity<ApiError> unexpectedInput() {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "Evaluation takes only a betId path."));
    }

    @ExceptionHandler(BetController.NoContribution.class)
    ResponseEntity<ApiError> pending() {
        return ResponseEntity.status(404).body(new ApiError("NO_CONTRIBUTION",
                "No contribution yet. Processing may be pending."));
    }

    @ExceptionHandler(PublicationFailed.class)
    ResponseEntity<ApiError> unconfirmed(PublicationFailed failure) {
        log.warn("Publication unconfirmed", failure.getCause());
        return ResponseEntity.status(503).body(new ApiError("PUBLICATION_FAILED", failure.getMessage()));
    }
}
