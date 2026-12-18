package com.sporty.jackpot;

import com.sporty.jackpot.domain.Bet;
import com.sporty.jackpot.persistence.JackpotConfig;
import org.junit.jupiter.params.provider.Arguments;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.junit.jupiter.params.provider.Arguments.arguments;

/** Shared inputs and hand-calculated expectations keep unit and end-to-end scenarios aligned. */
final class Cases {
    private Cases() {
    }

    static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    static Bet bet(String id, String pool, String stake) {
        return new Bet(id, "user-1", pool, decimal(stake));
    }

    /** One independent contribution followed by a draw and a replay. Expected amounts never call production code. */
    record Scenario(String name, JackpotConfig config, String stake, String amount, String snapshot,
                    String draw, boolean wins) {
        @Override
        public String toString() {
            return name + " -> +" + amount + ", " + (wins ? "pays " + snapshot : "loss at " + snapshot);
        }
    }

    private static JackpotConfig config(String initial, String balance, String contribution, String rate,
                                        String minimum, String decay, String reward, String chance, String limit) {
        return new JackpotConfig("pool", decimal(initial), decimal(balance), contribution, decimal(rate),
                decimal(minimum), decimal(decay), reward, decimal(chance), decimal(limit));
    }

    static JackpotConfig fixed(String rate, String chance) {
        return config("1000", "1000", "FIXED", rate, null, null, "FIXED", chance, null);
    }

    private static JackpotConfig linear(String balance) {
        return config("1000", balance, "LINEAR", "10", "2", "0.01", "LINEAR", "2", "2000");
    }

    static Stream<Scenario> scenarios() {
        JackpotConfig thirds = config("0", "0", "FIXED", "100", null, null, "LINEAR", "0", "3");
        return Stream.of(
                new Scenario("AC-01 fixed 5% and 1%", fixed("5", "1"), "20.00", "1.00", "1001.00", "42", false),
                new Scenario("AC-03 draw at 51.49%", linear("1500"), "100", "5", "1505", "51.49", false),
                new Scenario("AC-03 draw just below", linear("1500"), "100", "5", "1505", "51.48", true),
                new Scenario("AC-03 draw just above", linear("1500"), "100", "5", "1505", "51.50", false),
                new Scenario("AC-04 floor at limit", linear("1999"), "50", "1", "2000", "99.99", true),
                new Scenario("AC-04 floor beyond limit", linear("1999"), "100", "2", "2001", "99.99", true),
                new Scenario("AC-09 half cent", fixed("5", "0"), "0.10", "0.01", "1000.01", "0", false),
                new Scenario("AC-09 zero cents", fixed("5", "100"), "0.01", "0", "1000", "99.999", true),
                new Scenario("Zero rate, impossible win", fixed("0", "0"), "75", "0", "1000", "0", false),
                new Scenario("Full stake, certain win", fixed("100", "100"), "27.57", "27.57", "1027.57", "99.9", true),
                new Scenario("Linear starts at 10%, fixed chance", config("1000", "1000", "LINEAR", "10", "0",
                        "0.01", "FIXED", "20", "-1"), "50", "5", "1005", "20", false),
                new Scenario("Fixed rate ignores unused parameters", config("0", "0", "FIXED", "0", "-1",
                        "0", "FIXED", "100", "-1"), "10", "0", "0", "50", true),
                new Scenario("Linear maximum rate, zero minimum", config("0", "0", "LINEAR", "100", "0",
                        "1", "LINEAR", "0", "100"), "1", "1", "1", "0.99", true),
                new Scenario("Chance starts at 2%", linear("1000"), "0.01", "0", "1000", "2", false),
                new Scenario("Below one third", thirds, "1", "1", "1", "33.33333333333333333333", true),
                new Scenario("Above one third", thirds, "1", "1", "1", "33.33333333333333333334", false),
                new Scenario("Maximum stake stays exact", fixed("100", "100"), "9999999999999999.99",
                        "9999999999999999.99", "10000000000000999.99", "0", true)
        );
    }

    static Stream<Arguments> invalidConfigurations() {
        return Stream.of(
                arguments("negative seed", config("-1","0","FIXED","5",null,null,"FIXED","0",null), "initialPool"),
                arguments("balance below seed", linear("999"), "balance"),
                arguments("unknown share", config("0","0","BAD","1",null,null,"FIXED","1",null), "contributionPolicy"),
                arguments("unknown odds", config("0","0","FIXED","1",null,null,"BAD","1",null), "rewardPolicy"),
                arguments("missing rate", fixed(null, "0"), "rate"),
                arguments("negative rate", fixed("-0.01", "0"), "rate"),
                arguments("rate over 100", fixed("100.01", "0"), "rate"),
                arguments("missing chance", fixed("5", null), "chance"),
                arguments("negative chance", fixed("5", "-1"), "chance"),
                arguments("chance over 100", fixed("5", "101"), "chance"),
                arguments("missing start rate", variable(null, "1", "1", "1", "2"), "startRate"),
                arguments("negative start rate", variable("-1", "0", "1", "1", "2"), "startRate"),
                arguments("start over 100", variable("101", "0", "1", "1", "2"), "startRate"),
                arguments("missing floor", variable("10", null, "1", "1", "2"), "minRate"),
                arguments("negative floor", variable("10", "-1", "1", "1", "2"), "minRate"),
                arguments("equal rates", variable("10", "10", "1", "1", "2"), "minRate"),
                arguments("higher floor", variable("10", "11", "1", "1", "2"), "minRate"),
                arguments("missing decay", variable("10", "1", null, "1", "2"), "decay"),
                arguments("zero decay", variable("10", "1", "0", "1", "2"), "decay"),
                arguments("negative decay", variable("10", "1", "-1", "1", "2"), "decay"),
                arguments("missing starting chance", variable("10", "1", "1", null, "2"), "startChance"),
                arguments("negative starting chance", variable("10", "1", "1", "-1", "2"), "startChance"),
                arguments("certain starting chance", variable("10", "1", "1", "100", "2"), "startChance"),
                arguments("starting chance above 100", variable("10", "1", "1", "101", "2"), "startChance"),
                arguments("missing limit", variable("10", "1", "1", "0", null), "limit"),
                arguments("limit equals seed", variable("10", "1", "1", "0", "1"), "limit"),
                arguments("limit below seed", variable("10", "1", "1", "0", "0"), "limit")
        );
    }

    private static JackpotConfig variable(String start, String min, String decay, String chance, String limit) {
        return config("1", "1", "LINEAR", start, min, decay, "LINEAR", chance, limit);
    }

    static Stream<Arguments> conflicts() {
        return Stream.of(
                arguments("different owner", new Bet("same", "user-2", "classic", decimal("20"))),
                arguments("different pool", bet("same", "always-win", "20")),
                arguments("different stake", bet("same", "classic", "21"))
        );
    }

    static Stream<Arguments> invalidRequests() {
        String valid = """
                {"betId":"bad","userId":"user-1","jackpotId":"classic","betAmount":20.00}""";
        Stream<Arguments> ids = Stream.of("betId", "userId", "jackpotId").flatMap(key -> {
            String field = "\"" + key + "\":";
            String value = field + "\"" + switch (key) {
                case "betId" -> "bad";
                case "userId" -> "user-1";
                default -> "classic";
            } + "\"";
            return Stream.of(
                    arguments("missing " + key, valid.replace(value + ",", "")),
                    arguments("null " + key, valid.replace(value, field + "null")),
                    arguments("blank " + key, valid.replace(value, field + "\"  \"")),
                    arguments("empty " + key, valid.replace(value, field + "\"\"")),
                    arguments("oversize " + key, valid.replace(value, field + "\"" + "z".repeat(129) + "\"")),
                    arguments("numeric " + key, valid.replace(value, field + "12")));
        });
        return Stream.concat(ids, Stream.of(
                arguments("missing stake", valid.replace(",\"betAmount\":20.00", "")),
                arguments("null stake", valid.replace("20.00", "null")),
                arguments("AC-07 zero stake", valid.replace("20.00", "0")),
                arguments("negative stake", valid.replace("20.00", "-1")),
                arguments("fractional cent", valid.replace("20.00", "0.011")),
                arguments("extra zero", valid.replace("20.00", "1.000")),
                arguments("oversize stake", valid.replace("20.00", "10000000000000000")),
                arguments("malformed stake", valid.replace("20.00", "\"xyz\"")),
                arguments("quoted stake", valid.replace("20.00", "\"20.00\"")),
                arguments("non-path ID", valid.replace("bad", "a/b")),
                arguments("malformed JSON", "{"),
                arguments("trailing JSON", valid + "{}"),
                arguments("client payout", valid.replace("}", ",\"rewardAmount\":1}"))));
    }
}
