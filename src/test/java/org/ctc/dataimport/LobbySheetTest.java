package org.ctc.dataimport;

import java.util.ArrayList;
import java.util.List;
import org.ctc.domain.model.RaceSlipstream;
import org.ctc.domain.model.RaceStartType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class LobbySheetTest {

    static List<List<Object>> rows(String room, String... changes) {
        var rows = new ArrayList<List<Object>>();
        String text = """
                General
                Room Name|%s
                Track Settings
                Track|Test Ring Layout B Reverse
                No. of Laps|21
                Time Limit|--
                Time / Weather Settings
                Weather Selection Method|Preset Weather
                Preset Weather|S06
                Equal Conditions Mode|--
                Time ot the Day|Afternoon
                Variable Time Speed Rate|2x
                Custom Weather|--
                Race Settings
                Start Type|Grid Start with False Start Check
                Slipstream Strength|Real
                Tyre Wear Rate|4x
                Fuel Consumption Rate|3x
                Refuelling Speed|8 Litre/sec
                Initial Fuel|Default
                Qualifier Settings
                Time Limit|10 Minute(s)
                Tyre Wear Rate (Qualifier)|Off
                Initial Fuel|Same as During the Race
                Regulation Settings
                Usage Tyres|Racing
                Usable Tyre & Types|Soft, Medium, Hard, Intermediate, Wet
                Required Tyre Type Change|None""".formatted(room);
        for (String change : changes) {
            String label = change.substring(0, change.indexOf('|'));
            String replaced = text.replaceFirst("(?m)^" + java.util.regex.Pattern.quote(label) + "\\|.*$", java.util.regex.Matcher.quoteReplacement(change));
            text = replaced.equals(text) ? text + "\n" + change : replaced;
        }
        text.lines().forEach(line -> rows.add(new ArrayList<Object>(List.of(line.split("\\|")))));
        return rows;
    }

    @Test
    void givenSheetWithAQualifier_whenParsing_thenTheRaceValuesWin() {
        // when
        var sheet = LobbySheet.parse("Test Car", rows("CTC - 2025 - MD1 - T-A vs. T-B"));

        // then
        assertThat(sheet.room()).isEqualTo(new LobbySheet.Room(2025, "MD1", "T-A", "T-B"));
        assertThat(sheet.laps()).isEqualTo(21);
        assertThat(sheet.minutes()).as("the ten minutes belong to the qualifier").isNull();
        assertThat(sheet.initialFuel()).isEqualTo("Default");
        assertThat(sheet.weather()).isEqualTo("Preset S06");
        assertThat(sheet.timeOfDay()).isEqualTo("Afternoon");
        assertThat(sheet.timeMultiplier()).isEqualTo(2);
        assertThat(List.of(sheet.tyreWear(), sheet.fuelConsumption(), sheet.refuelingSpeed())).containsExactly(4, 3, 8);
        assertThat(sheet.availableTyres()).isEqualTo("Soft, Medium, Hard, I, W");
        assertThat(sheet.mandatoryTyres()).as("the row of the compounds before 2026").isEqualTo("None");
        assertThat(sheet.startType()).isEqualTo(RaceStartType.GRID_FALSE_START);
        assertThat(sheet.slipstream()).isEqualTo(RaceSlipstream.REAL);
        assertThat(sheet.requiredPitStops()).as("no row, no value").isNull();
    }

    @Test
    void givenRaceByTime_whenParsing_thenItStatesMinutesAndEveryRacingTyre() {
        // when
        var sheet = LobbySheet.parse("Race 1", rows("CTC - 2024 - MD1 - A vs. B", "No. of Laps|--", "Time Limit|30 Minute(s)", "Usable Tyre & Types|All"));

        // then
        assertThat(sheet.laps()).isNull();
        assertThat(sheet.minutes()).isEqualTo(30);
        assertThat(sheet.availableTyres()).isEqualTo("All");
    }

    @Test
    void givenCustomWeatherAndRequiredTyres_whenParsing_thenKeepTheTextOfTheSheet() {
        // when
        var sheet = LobbySheet.parse("Test Car", rows("CTC - 2026 - MD1 - A vs. B", "Weather Selection Method|Custom Weather",
                "Preset Weather|--", "Custom Weather|All Random", "Required Tyre Type|Soft, Medium, Hard"));

        // then
        assertThat(sheet.weather()).isEqualTo("Custom All Random");
        assertThat(sheet.mandatoryTyres()).isEqualTo("Soft, Medium, Hard");
    }

    @Test
    void givenEndlessRoomName_whenParsing_thenItIsRefusedUnread() {
        // given
        String name = "CTC - 2026 - " + "a - ".repeat(5000) + " ".repeat(5000) + "A vs. B";

        // when
        var sheet = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> LobbySheet.parse("Race 1", rows(name)));

        // then
        assertThat(sheet.room()).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "CTC - 2026 - QF - P1R vs. AHR 2; QF; P1R; AHR 2",
            "CTC - 2026 - PM - GXR vs. TNR C; PM; GXR; TNR C",
            "CTC - 2026 - 3rd Place Final - CLR 2 vs. CLR 1; 3rd Place Final; CLR 2; CLR 1",
            "CTC - 2026 - Final - P1R vs. AHR 1 - Race 1; Final - Race 1; P1R; AHR 1",
            "CTC - 2026 - Final - Race 2 - P1R vs. AHR 1; Final - Race 2; P1R; AHR 1",
            "CTC - 2026 - MD5- ART vs. MRL; MD5; ART; MRL",
            "CTC – 2026 –MD5 – T-A vs. T-B; MD5; T-A; T-B",
            "CTC - 2026 - Places 5-8 - Match 1 - T-A vs. T-B; Places 5-8 - Match 1; T-A; T-B"})
    void givenRoomName_whenParsing_thenReadMatchdayAndTeams(String room, String matchday, String home, String away) {
        // when / then
        assertThat(LobbySheet.parse("Race 1", rows(room)).room()).isEqualTo(new LobbySheet.Room(2026, matchday, home, away));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {"Cusom Weather; --; All Random; Custom All Random", "Custm Wether; --; All Random; Custom All Random",
            "Preset Wheather; S06; --; Preset S06"})
    void givenMisspelledWeatherMethod_whenParsing_thenItIsRecognised(String method, String preset, String custom, String expected) {
        // when
        var sheet = LobbySheet.parse("Test Car", rows("CTC - 2026 - MD1 - A vs. B", "Weather Selection Method|" + method,
                "Preset Weather|" + preset, "Custom Weather|" + custom));

        // then
        assertThat(sheet.weather()).isEqualTo(expected);
        assertThat(sheet.weatherProblem()).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', nullValues = "null", value = {
            "Random Weather; --; All Random; the sheet states the unknown selection method \"Random Weather\"",
            "Custom Weather; S06; --; the sheet states \"Custom Weather\" without its value",
            "--; S06; --; the sheet states \"S06\" without a selection method",
            "--; --; All Random; the sheet states \"All Random\" without a selection method",
            "--; --; --; null"})
    void givenUnreadableWeather_whenParsing_thenSayWhy(String method, String preset, String custom, String problem) {
        // when
        var sheet = LobbySheet.parse("Test Car", rows("CTC - 2026 - MD1 - A vs. B", "Weather Selection Method|" + method,
                "Preset Weather|" + preset, "Custom Weather|" + custom));

        // then
        assertThat(sheet.weather()).isNull();
        assertThat(sheet.weatherProblem()).isEqualTo(problem);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "Tyre Wear Rate|Off; tyreWear",
            "Start Type|Flying; startType", "Preset Weather|--; weather", "Weather Selection Method|--; weather"})
    void givenUnknownValue_whenParsing_thenLeaveItOpen(String change, String field) throws Exception {
        // when
        var sheet = LobbySheet.parse("Test Car", rows("CTC - 2025 - MD1 - A vs. B", change));

        // then
        assertThat(LobbySheet.class.getMethod(field).invoke(sheet)).as(field).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {"None", "--"})
    void givenNoRequiredTyre_whenParsing_thenThereIsNoObligation(String text) {
        // when / then
        assertThat(LobbySheet.parse("Test Car", rows("CTC - 2026 - MD1 - A vs. B", "Required Tyre Type|" + text)).mandatoryTyres()).isEqualTo("None");
    }

    @Test
    void givenSheetOf2026WithTheSwitch_whenParsing_thenOnlyTheCompoundsCount() {
        // given
        var rows = rows("CTC - 2026 - MD1 - A vs. B");
        rows.removeIf(row -> row.getFirst().equals("Required Tyre Type Change"));
        rows.add(rows.indexOf(List.<Object>of("Qualifier Settings")), List.of("Required Tyre Type Change", "On"));

        // when / then
        assertThat(LobbySheet.parse("Test Car", rows).mandatoryTyres()).as("the switch alone").isNull();
        rows.add(List.of("Required Tyre Type", "Soft, Hard"));
        assertThat(LobbySheet.parse("Test Car", rows).mandatoryTyres()).isEqualTo("Soft, Hard");
    }

    @Test
    void givenOtherContent_whenParsing_thenItIsNoLobbySheet() {
        // when / then
        assertThat(LobbySheet.parse("Race 1", List.of(List.of("Team", "PSN ID"), List.of(), List.of("A", "x")))).isNull();
        assertThat(LobbySheet.parse("Race 1", rows("Friday fun")).room()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"CTC – 2026 – Places 9-12 - Match 2 – T-A vs. T-B, Places 9-12 - Match 2",
            "CTC – 2026 – Places 5-8 - Match 1 - Race 2 – T-A vs. T-B, Places 5-8 - Match 1 - Race 2", "CTC - 2026 - MD 1 - T-A vs T-B, MD 1"})
    void givenMatchdayWithSeparators_whenParsing_thenTheRoomKeepsItsWholeName(String room, String matchday) {
        // when / then
        assertThat(LobbySheet.parse("Race 1", rows(room)).room()).isEqualTo(new LobbySheet.Room(2026, matchday, "T-A", "T-B"));
    }
}
