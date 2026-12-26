package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PowerRankingBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SEASON = UUID.randomUUID().toString();
    private static final String MATCHDAY = UUID.randomUUID().toString();
    private static final String ROUND = UUID.randomUUID().toString();
    private static final String TEAM = UUID.randomUUID().toString();

    @Test
    void givenOneRankingPerStand_whenValidating_thenAccepted() {
        // given
        var validator = validator(34);

        // when / then
        assertThatCode(() -> {
            validator.accept("power_rankings", row());
            validator.accept("power_rankings", row().put("matchday", MATCHDAY).put("subtitle", "Opening night"));
            validator.accept("power_rankings", row().put("playoffRound", ROUND));
        }).doesNotThrowAnyException();
    }

    @Test
    void givenOlderSchemaWithRanking_whenAccepting_thenRejected() {
        // when / then
        assertThatThrownBy(() -> validator(33).accept("power_rankings", row()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("backup schema 34");
    }

    @Test
    void givenSecondRankingForAStand_whenAccepting_thenRejected() {
        // given
        var validator = validator(34);
        validator.accept("power_rankings", row());

        // when / then
        assertThatThrownBy(() -> validator.accept("power_rankings", row()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("repeats a stand");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRows")
    void givenInvalidRow_whenAccepting_thenRejected(String name, Consumer<ObjectNode> change) {
        // given
        var row = row();
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> validator(34).accept("power_rankings", row)).as(name).isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(
                invalid("unknown season", row -> row.put("season", UUID.randomUUID().toString())),
                invalid("unknown matchday", row -> row.put("matchday", UUID.randomUUID().toString())),
                invalid("unknown round", row -> row.put("playoffRound", UUID.randomUUID().toString())),
                invalid("matchday and round", row -> row.put("matchday", MATCHDAY).put("playoffRound", ROUND)),
                invalid("no order", row -> row.remove("teamOrder")),
                invalid("empty order", row -> row.put("teamOrder", "")),
                invalid("trailing comma", row -> row.put("teamOrder", TEAM + ",")),
                invalid("team twice", row -> row.put("teamOrder", TEAM + "," + TEAM)),
                invalid("order too long", row -> row.put("teamOrder", "x".repeat(4001))),
                invalid("blank subtitle", row -> row.put("subtitle", " ")),
                invalid("long subtitle", row -> row.put("subtitle", "x".repeat(121))),
                invalid("no timestamp", row -> row.remove("updatedAt")));
    }

    private static Arguments invalid(String name, Consumer<ObjectNode> change) {
        return Arguments.of(name, change);
    }

    private static PowerRankingBackupValidator validator(int version) {
        var validator = new PowerRankingBackupValidator(version);
        validator.accept("seasons", JSON.createObjectNode().put("id", SEASON));
        validator.accept("matchdays", JSON.createObjectNode().put("id", MATCHDAY));
        validator.accept("playoff_rounds", JSON.createObjectNode().put("id", ROUND));
        return validator;
    }

    private static ObjectNode row() {
        return JSON.createObjectNode().put("id", UUID.randomUUID().toString()).put("season", SEASON)
                .put("teamOrder", TEAM + "," + UUID.randomUUID())
                .put("createdAt", "2026-12-26T12:00:00").put("updatedAt", "2026-12-26T12:00:00");
    }
}
