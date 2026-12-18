package com.sporty.jackpot.kafka;

/** Delivery was not confirmed. A caller may safely resubmit the same ID even if the broker accepted it. */
public class PublicationFailed extends RuntimeException {
    public PublicationFailed(Throwable cause) {
        super("Kafka did not confirm delivery. Retry with the same betId.", cause);
    }
}
