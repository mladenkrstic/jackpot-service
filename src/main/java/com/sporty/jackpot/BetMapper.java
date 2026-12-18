package com.sporty.jackpot;

import com.sporty.jackpot.api.model.AcceptedBet;
import com.sporty.jackpot.api.model.BetRequest;
import com.sporty.jackpot.api.model.EvaluationResponse;
import com.sporty.jackpot.domain.Bet;
import com.sporty.jackpot.domain.Evaluation;
import com.sporty.jackpot.kafka.BetSubmittedEvent;
import org.mapstruct.Javadoc;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** Separates the generated HTTP contract, immutable event and domain. Only the stored reward can supply a payout. */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
@Javadoc("Copies submitted fields across the Kafka boundary and flattens the stored prize for HTTP replay.")
public interface BetMapper {
    /** Preserve the submitted stake through publication, before any share is calculated. */
    BetSubmittedEvent toEvent(BetRequest request);

    /** The acknowledgement exposes only the ID needed to request evaluation. */
    AcceptedBet accepted(BetSubmittedEvent event);

    /** Construct a validated bet even when the producer did not use this service's HTTP endpoint. */
    Bet toBet(BetSubmittedEvent event);

    /** Map a loss without inventing a zero payout. */
    @Mapping(target = "rewardAmount", source = "reward.amount")
    EvaluationResponse response(Evaluation evaluation);
}
