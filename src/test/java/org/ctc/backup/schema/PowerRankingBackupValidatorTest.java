package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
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
    private static final String OTHER_SEASON = UUID.randomUUID().toString();
    private static final String OTHER_MATCHDAY = UUID.randomUUID().toString();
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
            validator.accept("power_rankings", row().put("matchday", MATCHDAY).put("subtitle", "Opening night").put("teams", TEAM + ":85"));
            validator.accept("power_rankings", row().put("playoffRound", ROUND).put("teams", TEAM + ":"));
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
                invalid("matchday of another season", row -> row.put("matchday", OTHER_MATCHDAY).put("teams", TEAM + ":85")),
                invalid("unknown round", row -> row.put("playoffRound", UUID.randomUUID().toString())),
                invalid("matchday and round", row -> row.put("matchday", MATCHDAY).put("playoffRound", ROUND).put("teams", TEAM + ":85")),
                invalid("no order", row -> row.remove("teams")),
                invalid("empty order", row -> row.put("teams", "")),
                invalid("trailing comma", row -> row.put("teams", TEAM + ",")),
                invalid("team twice", row -> row.put("teams", TEAM + "," + TEAM)),
                invalid("rated pre-season", row -> row.put("teams", TEAM + ":85")),
                invalid("matchday without ratings", row -> row.put("matchday", MATCHDAY)),
                invalid("rating too high", row -> row.put("matchday", MATCHDAY).put("teams", TEAM + ":100")),
                invalid("rating no number", row -> row.put("matchday", MATCHDAY).put("teams", TEAM + ":x")),
                invalid("order too long", row -> row.put("teams", "x".repeat(4001))),
                invalid("blank subtitle", row -> row.put("subtitle", " ")),
                invalid("long subtitle", row -> row.put("subtitle", "x".repeat(121))),
                invalid("no timestamp", row -> row.remove("updatedAt")));
    }

    private static Arguments invalid(String name, Consumer<ObjectNode> change) {
        return Arguments.of(name, change);
    }

    private static PowerRankingBackupValidator validator(int version) {
        var validator = new PowerRankingBackupValidator(version);
        for (var season : List.of(SEASON, OTHER_SEASON)) {
            validator.accept("seasons", JSON.createObjectNode().put("id", season));
            validator.accept("season_phases", JSON.createObjectNode().put("id", "phase-" + season).put("season", season));
        }
        validator.accept("matchdays", JSON.createObjectNode().put("id", MATCHDAY).put("phase", "phase-" + SEASON));
        validator.accept("matchdays", JSON.createObjectNode().put("id", OTHER_MATCHDAY).put("phase", "phase-" + OTHER_SEASON));
        validator.accept("playoffs", JSON.createObjectNode().put("id", "playoff").put("phase", "phase-" + SEASON));
        validator.accept("playoff_rounds", JSON.createObjectNode().put("id", ROUND).put("playoff", "playoff"));
        return validator;
    }

    private static ObjectNode row() {
        return JSON.createObjectNode().put("id", UUID.randomUUID().toString()).put("season", SEASON)
                .put("teams", TEAM + "," + UUID.randomUUID())
                .put("createdAt", "2026-12-26T12:00:00").put("updatedAt", "2026-12-26T12:00:00");
    }
}
