package com.sporty.jackpot;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.ConfluentKafkaContainer;

import static org.assertj.core.api.Assertions.assertThat;

/** Uses a disposable second broker so a real outage cannot pollute committed offsets or the other scenarios. */
@Testcontainers
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:outage",
        "spring.kafka.producer.properties.max.block.ms=1500",
        "logging.level.org.apache.kafka=ERROR"
})
class BrokerFailureIT extends HttpFixture {
    @Container
    static final ConfluentKafkaContainer KAFKA = new ConfluentKafkaContainer(IMAGE);

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    /** With a provisioned topic, stop the broker before publication. HTTP must report uncertainty, never 202. */
    @Test
    void outageBeforePublication(@Autowired KafkaListenerEndpointRegistry listeners) {
        listeners.stop();
        KAFKA.stop();
        var response = post("/bets", body("outage", "classic", "20.00"), 503);
        assertThat(response.path("code").asText()).isEqualTo("PUBLICATION_FAILED");
        assertThat(response.path("message").asText()).contains("same betId");
    }
}
