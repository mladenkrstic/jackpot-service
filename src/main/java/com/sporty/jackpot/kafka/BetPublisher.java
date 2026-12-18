package com.sporty.jackpot.kafka;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Publishes once per request, using the pool as partition key. Never waits for the contribution transaction. */
@Component
public class BetPublisher {
    private final KafkaTemplate<String, BetSubmittedEvent> kafka;
    private final Duration timeout;

    public BetPublisher(KafkaTemplate<String, BetSubmittedEvent> kafka,
                        @Value("${jackpot.ack-timeout:6s}") Duration timeout) {
        this.kafka = kafka;
        this.timeout = timeout;
    }

    /** Only a broker acknowledgement allows the controller to send 202. A timeout leaves delivery uncertain. */
    public void publish(BetSubmittedEvent event) {
        try {
            kafka.send(BetSubmittedEvent.TOPIC, event.jackpotId(), event)
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new PublicationFailed(interrupted);
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            throw new PublicationFailed(failure);
        }
    }
}
