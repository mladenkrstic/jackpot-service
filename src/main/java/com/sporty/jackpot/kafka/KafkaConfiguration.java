package com.sporty.jackpot.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.util.backoff.FixedBackOff;

/** Provisions three keyed partitions and decodes the JSON contract without trusting producer Java type headers. */
@Configuration
public class KafkaConfiguration {
    private static final Logger log = LoggerFactory.getLogger(KafkaConfiguration.class);

    @Bean
    NewTopic jackpotBets() {
        return TopicBuilder.name(BetSubmittedEvent.TOPIC).partitions(3).replicas(1).build();
    }

    /** Match Boot's listener factory signature. The value type is fixed by this decoder, never by a header. */
    @Bean
    ConsumerFactory<Object, Object> betConsumers(KafkaProperties properties, ObjectMapper json) {
        var factory = new DefaultKafkaConsumerFactory<Object, Object>(properties.buildConsumerProperties(null));
        factory.setValueDeserializerSupplier(() -> new ErrorHandlingDeserializer<>(
                new JsonDeserializer<>(json.constructType(BetSubmittedEvent.class), json, false)));
        return factory;
    }

    /** Spring classifies deserialization errors as fatal. Retry transient failures without advancing the offset. */
    @Bean
    DefaultErrorHandler errorHandler() {
        return new DefaultErrorHandler((record, failure) ->
                log.warn("Discarding unreadable record {}-{} at offset {} ({})", record.topic(), record.partition(),
                        record.offset(), failure.getMessage()), new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
    }
}
