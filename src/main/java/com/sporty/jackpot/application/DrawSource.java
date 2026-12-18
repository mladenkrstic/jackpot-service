package com.sporty.jackpot.application;

import java.math.BigDecimal;

/** Supplies independent uniform percentage draws in [0, 100). Replayed evaluations never call this port. */
@FunctionalInterface
public interface DrawSource {
    BigDecimal next();
}
