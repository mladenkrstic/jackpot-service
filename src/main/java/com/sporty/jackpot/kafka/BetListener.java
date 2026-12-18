package com.sporty.jackpot.kafka;

import com.sporty.jackpot.BetMapper;
import com.sporty.jackpot.application.ContributionResult;
import com.sporty.jackpot.application.JackpotService;
import com.sporty.jackpot.domain.Bet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

/** Processes a receipt only. Normal return permits an offset commit after a DB commit or a terminal rejection. */
@Component
public class BetListener {
    private static final Logger log = LoggerFactory.getLogger(BetListener.class);
    private final BetMapper mapper;
    private final JackpotService service;

    public BetListener(BetMapper mapper, JackpotService service) {
        this.mapper = mapper;
        this.service = service;
    }

    /** Discard invalid input explicitly. Storage exceptions escape so the container retries the record. */
    @KafkaListener(id = "contributions", idIsGroup = false, topics = BetSubmittedEvent.TOPIC)
    public void onBet(@Payload(required = false) BetSubmittedEvent event) {
        if (event == null) {
            log.warn("Ignoring empty bet event");
            return;
        }
        Bet bet;
        try {
            bet = mapper.toBet(event);
        } catch (IllegalArgumentException invalid) {
            log.warn("Discarding invalid bet event: {}", invalid.getMessage());
            return;
        }
        ContributionResult result = service.contribute(bet);
        if (result == ContributionResult.CONFLICT || result == ContributionResult.UNKNOWN_JACKPOT) {
            log.warn("Rejected bet {}: {}", bet.betId(), result);
        }
    }
}
