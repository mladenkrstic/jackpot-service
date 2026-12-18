package com.sporty.jackpot;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Independent Kafka client observing offsets and raw JSON, so the service cannot validate its own wire format. */
final class KafkaProbe implements AutoCloseable {
    private static final String TOPIC = "jackpot-bets";
    private final Map<String, Object> options;
    private final Admin admin;
    private final Map<TopicPartition, OffsetSpec> partitions;

    KafkaProbe(String brokers) throws Exception {
        options = Map.of("bootstrap.servers", brokers);
        admin = Admin.create(options);
        var topic = admin.describeTopics(List.of(TOPIC)).allTopicNames().get(10, TimeUnit.SECONDS).get(TOPIC);
        partitions = topic.partitions().stream().collect(Collectors.toMap(
                p -> new TopicPartition(TOPIC, p.partition()), p -> OffsetSpec.latest()));
        assertThat(partitions).hasSize(3);
    }

    Map<TopicPartition, Long> ends() throws Exception {
        return admin.listOffsets(partitions).all().get(5, TimeUnit.SECONDS).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().offset()));
    }

    /** HTTP 202 implies the offset already exists. Wait until the application group has committed past it. */
    void awaitProcessed(Map<TopicPartition, Long> before) throws Exception {
        Map<TopicPartition, Long> after = ends();
        var changed = after.keySet().stream().filter(p -> !after.get(p).equals(before.get(p))).toList();
        assertThat(changed).hasSize(1);
        TopicPartition partition = changed.getFirst();
        long end = after.get(partition);
        assertThat(end).isEqualTo(before.get(partition) + 1);
        await().alias("jackpot-contributions commit " + partition + " to " + end)
                .atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                    var offsets = admin.listConsumerGroupOffsets("jackpot-contributions")
                            .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                    assertThat(offsets).containsKey(partition);
                    assertThat(offsets.get(partition).offset()).isGreaterThanOrEqualTo(end);
                });
    }

    /** Read only records produced after the supplied boundary, bypassing Spring's JSON deserializer. */
    String publishedJson(Map<TopicPartition, Long> before, String key) {
        try (var reader = new KafkaConsumer<>(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                options.get("bootstrap.servers"), ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false),
                new StringDeserializer(), new StringDeserializer())) {
            reader.assign(before.keySet());
            before.forEach(reader::seek);
            var records = reader.poll(Duration.ofSeconds(10));
            assertThat(records.count()).isOne();
            var record = records.iterator().next();
            assertThat(record.topic()).isEqualTo(TOPIC);
            assertThat(record.key()).isEqualTo(key);
            assertThat(record.headers().lastHeader("__TypeId__")).isNull();
            return record.value();
        }
    }

    /** Write literal example or invalid JSON independently of the application serializer. */
    void sendRaw(String key, String json) throws Exception {
        try (var writer = new KafkaProducer<>(options, new StringSerializer(), new StringSerializer())) {
            writer.send(new ProducerRecord<>(TOPIC, key, json)).get(10, TimeUnit.SECONDS);
        }
    }

    @Override
    public void close() {
        admin.close();
    }
}
