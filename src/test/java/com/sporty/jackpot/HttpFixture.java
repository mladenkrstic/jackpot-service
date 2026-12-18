package com.sporty.jackpot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/** Sends JSON over the random HTTP port and reads exact decimals, including the largest accepted stake. */
abstract class HttpFixture {
    static final String IMAGE = "confluentinc/cp-kafka:7.9.2";
    static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    @Autowired
    TestRestTemplate http;

    JsonNode post(String path, String body, int status) {
        HttpHeaders headers = new HttpHeaders();
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        var response = http.postForEntity(path, new HttpEntity<>(body, headers), String.class);
        org.assertj.core.api.Assertions.assertThat(response.getStatusCode().value())
                .as("POST %s returned %s", path, response.getBody()).isEqualTo(status);
        try {
            return JSON.readTree(response.getBody());
        } catch (JsonProcessingException e) {
            throw new AssertionError("Invalid JSON in " + response, e);
        }
    }

    static String body(String id, String pool, String amount) {
        return """
                {"betId":"%s","userId":"user-1","jackpotId":"%s","betAmount":%s}""".formatted(id, pool, amount);
    }
}
