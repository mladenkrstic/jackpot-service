package com.sporty.jackpot;

import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.sporty.jackpot.application.DrawSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;

/** Runs submission, asynchronous contributions and HTTP reward evaluation against one in-memory database. */
@SpringBootApplication
public class JackpotApplication {
    public static void main(String[] args) {
        SpringApplication.run(JackpotApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Uniform over 10^16 possible draws, with no binary floating-point conversion. */
    @Bean
    DrawSource drawSource() {
        SecureRandom random = new SecureRandom();
        return () -> BigDecimal.valueOf(random.nextLong(10_000_000_000_000_000L), 14);
    }

    /** Enforce the wire types at both entry points, including numeric-looking strings and IDs. */
    @Bean
    Jackson2ObjectMapperBuilderCustomizer strictJson() {
        return builder -> builder.postConfigurer(mapper -> {
            mapper.coercionConfigFor(BigDecimal.class)
                    .setCoercion(CoercionInputShape.String, CoercionAction.Fail);
            mapper.coercionConfigFor(String.class)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        });
    }
}
