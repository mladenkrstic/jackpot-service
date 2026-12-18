package com.sporty.jackpot.http;

import com.sporty.jackpot.BetMapper;
import com.sporty.jackpot.api.BetsApi;
import com.sporty.jackpot.api.model.AcceptedBet;
import com.sporty.jackpot.api.model.BetRequest;
import com.sporty.jackpot.api.model.EvaluationResponse;
import com.sporty.jackpot.application.JackpotService;
import com.sporty.jackpot.kafka.BetPublisher;
import com.sporty.jackpot.kafka.BetSubmittedEvent;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * Listen to Yourself: this service publishes the bet and consumes it asynchronously.
 * HTTP 202 confirms Kafka acceptance only. The caller requests evaluation separately
 * and may see a temporary 404 before the contribution commits.
 */
@RestController
public class BetController implements BetsApi {
    private final BetMapper mapper;
    private final BetPublisher publisher;
    private final JackpotService service;
    private final HttpServletRequest request;

    public BetController(BetMapper mapper, BetPublisher publisher, JackpotService service, HttpServletRequest request) {
        this.mapper = mapper;
        this.publisher = publisher;
        this.service = service;
        this.request = request;
    }

    @Override
    public ResponseEntity<AcceptedBet> submitBet(BetRequest body) {
        BetSubmittedEvent event = mapper.toEvent(body);
        publisher.publish(event);
        return ResponseEntity.accepted().body(mapper.accepted(event));
    }

    @Override
    public ResponseEntity<EvaluationResponse> evaluateBet(String betId) {
        if (request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null
                || request.getQueryString() != null) {
            throw new UnexpectedInput();
        }
        return ResponseEntity.ok(mapper.response(service.evaluate(betId).orElseThrow(NoContribution::new)));
    }

    /** The caller must never supply a draw, pool or payee to evaluation. */
    static class UnexpectedInput extends RuntimeException {
    }

    /** Signals that evaluation cannot yet distinguish a pending event from an ineligible bet. */
    static class NoContribution extends RuntimeException {
    }
}
