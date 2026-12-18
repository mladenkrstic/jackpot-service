package com.sporty.jackpot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sporty.jackpot.api.model.BetRequest;
import com.sporty.jackpot.application.JackpotService;
import com.sporty.jackpot.http.BetController;
import com.sporty.jackpot.kafka.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static com.sporty.jackpot.Cases.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the generated request validation, real publisher and real listener with no broker or application context. */
class BoundaryTest {
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private static final ObjectMapper JSON = strictMapper();
    private static final BetMapper MAPPER = Mappers.getMapper(BetMapper.class);
    private static final BetSubmittedEvent EVENT = new BetSubmittedEvent("a", "user-1", "classic", decimal("20.00"));
    private final KafkaTemplate<String, BetSubmittedEvent> kafka = mock();
    private final JackpotService service = mock(JackpotService.class);
    private final BetPublisher publisher = new BetPublisher(kafka, Duration.ofMillis(100));
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final BetController controller = new BetController(MAPPER, publisher, service, request);

    private static ObjectMapper strictMapper() {
        Jackson2ObjectMapperBuilder builder = Jackson2ObjectMapperBuilder.json();
        new JackpotApplication().strictJson().customize(builder);
        return builder.build().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** Reject malformed wire input or bean constraints before a publish, including AC-07 zero stake. */
    @ParameterizedTest(name = "{0} -> invalid request")
    @MethodSource("com.sporty.jackpot.Cases#invalidRequests")
    void invalidSubmission(String name, String body) {
        try {
            BetRequest input = JSON.readValue(body, BetRequest.class);
            assertThat(VALIDATOR.validate(input)).as(name).isNotEmpty();
        } catch (JsonProcessingException rejected) {
            assertThat(rejected.getMessage()).isNotBlank();
        }
    }

    /** Read the independent wire example in each direction so a shared mapping error cannot silently rename fields. */
    @Test
    void eventContract() throws Exception {
        byte[] example = new ClassPathResource("bet-submitted.json").getContentAsByteArray();
        var input = new BetRequest("bet-1", "user-1", "always-win", decimal("20.00"));
        var event = MAPPER.toEvent(input);
        assertThat(JSON.readTree(JSON.writeValueAsBytes(event))).isEqualTo(JSON.readTree(example));
        assertThat(MAPPER.toBet(JSON.readValue(example, BetSubmittedEvent.class)))
                .isEqualTo(bet("bet-1", "always-win", "20"));
    }

    /** A confirmed send must use the jackpot key and return only the accepted ID without querying the service. */
    @Test
    void acceptedAfterAcknowledgement() {
        when(kafka.send("jackpot-bets", "classic", EVENT)).thenReturn(CompletableFuture.completedFuture(mock()));
        var response = controller.submitBet(new BetRequest("a", "user-1", "classic", decimal("20.00")));
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getBody().getBetId()).isEqualTo("a");
        verify(kafka).send("jackpot-bets", "classic", EVENT);
        verifyNoInteractions(service);
    }

    /** Both rejection before enqueue and a failed broker future must escape without returning 202. */
    @ParameterizedTest(name = "synchronous failure = {0} -> unconfirmed")
    @ValueSource(booleans = {true, false})
    void brokerFailure(boolean immediate) {
        RuntimeException failure = new IllegalStateException("broker unavailable");
        var send = when(kafka.send("jackpot-bets", "classic", EVENT));
        if (immediate) {
            send.thenThrow(failure);
        } else {
            send.thenReturn(CompletableFuture.failedFuture(failure));
        }
        assertThatThrownBy(() -> controller.submitBet(new BetRequest("a", "user-1", "classic", decimal("20.00"))))
                .isInstanceOf(PublicationFailed.class).hasRootCause(failure);
        verifyNoInteractions(service);
    }

    /** An unresolved acknowledgement times out even if it might later succeed. No second send is attempted. */
    @Test
    void missingAcknowledgement() {
        CompletableFuture<SendResult<String, BetSubmittedEvent>> pending = new CompletableFuture<>();
        when(kafka.send("jackpot-bets", "classic", EVENT)).thenReturn(pending);
        assertThatThrownBy(() -> publisher.publish(EVENT)).isInstanceOf(PublicationFailed.class)
                .hasCauseInstanceOf(TimeoutException.class);
        verify(kafka).send("jackpot-bets", "classic", EVENT);
        assertThat(pending).isNotDone();
    }

    /** A valid event delegates once and never evaluates. An exception must escape to prevent offset advancement. */
    @Test
    void listenerDelegatesAndPropagatesFailures() {
        BetListener listener = new BetListener(MAPPER, service);
        var bet = bet("a", "classic", "20");
        when(service.contribute(bet)).thenThrow(new IllegalStateException("transient"))
                .thenReturn(com.sporty.jackpot.application.ContributionResult.APPLIED);
        assertThatThrownBy(() -> listener.onBet(EVENT)).hasMessage("transient");
        listener.onBet(EVENT);
        verify(service, times(2)).contribute(bet);
        verifyNoMoreInteractions(service);
    }

    /** Messages that bypass HTTP must still fail JSON decoding or domain validation before any database call. */
    @ParameterizedTest(name = "{0} -> discard event")
    @MethodSource("com.sporty.jackpot.Cases#invalidRequests")
    void discardsInvalidEvents(String name, String payload) {
        BetListener listener = new BetListener(MAPPER, service);
        try {
            listener.onBet(JSON.readValue(payload, BetSubmittedEvent.class));
        } catch (JsonProcessingException rejected) {
            assertThat(rejected.getMessage()).as(name).isNotBlank();
        }
        verifyNoInteractions(service);
    }

    /** An evaluation with a client-supplied draw or balance must fail before any decision is requested. */
    @ParameterizedTest(name = "{0} -> reject additional evaluation inputs")
    @ValueSource(strings = {"body", "query"})
    void refusesClientPayout(String extra) {
        if (extra.equals("body")) {
            when(request.getContentLengthLong()).thenReturn(20L);
        } else {
            when(request.getQueryString()).thenReturn("draw=0");
        }
        assertThatThrownBy(() -> controller.evaluateBet("a")).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(service);
    }
}
