package org.ctc.domain.service;

import org.ctc.domain.model.LobbyRulesProfile;
import org.ctc.domain.model.PickTyre;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class RaceTyreFormChoicesTest {
    @Test
    void givenRacingHardAndAutomaticWetTyres_whenOpeningNativeForm_thenSelectOnlyHardAndOfferOnlyHardAsMandatory() {
        // given / when
        var choices = RaceTyreFormChoices.from(LobbyRulesProfile.LEGACY, null, null, "RH, I, W", "RH");
        // then
        assertThat(choices.available()).containsExactly(PickTyre.RS, PickTyre.RM, PickTyre.RH);
        assertThat(choices.selectedAvailable()).containsExactly("RH");
        assertThat(choices.mandatory()).containsExactly(PickTyre.RH);
        assertThat(choices.retainedAvailable()).isNull();
    }

    @Test
    void givenHistoricalWetOnlyText_whenOpeningNativeForm_thenRetainItExplicitlyInsteadOfRenderingAnEmptySelection() {
        // given / when
        var choices = RaceTyreFormChoices.from(LobbyRulesProfile.LEGACY, null, null, "I, W", "None");
        // then
        assertThat(choices.selectedAvailable()).isEmpty();
        assertThat(choices.retainedAvailable()).isEqualTo("I, W");
    }

    @Test
    void givenNoAvailableSelection_whenOpeningNativeForm_thenOfferNoMandatoryCompounds() {
        // given / when
        var choices = RaceTyreFormChoices.from(LobbyRulesProfile.LEGACY, null, null, null, null);
        // then
        assertThat(choices.mandatory()).isEmpty();
        assertThat(choices.selectedMandatory()).containsExactly("None");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            -          | -      | No tyres chosen yet. Setup graphics and the trailer need them.
            RS, RM, RH | None   | Available: Racing Soft, Racing Medium, Racing Hard. Mandatory: none.
            RS, RM     | RM     | Available: Racing Soft, Racing Medium. Mandatory: Racing Medium.
            Softs      | None   | This older text is kept until you choose tyres.
            RS         | Softs  | This older text is kept until you choose tyres.
            """)
    void givenStoredTyres_whenOpeningNativeForm_thenSayWhatIsChosen(String available, String mandatory, String summary) {
        assertThat(RaceTyreFormChoices.from(LobbyRulesProfile.LEGACY, null, null, available, mandatory).getSummary()).isEqualTo(summary);
    }

    @Test
    void givenBothFamilies_whenShowingARejectedForm_thenAskForOneOfThem() {
        var tyres = java.util.List.of(PickTyre.RS, PickTyre.SS);
        var options = new RaceTyreFormChoices.Options(tyres, tyres, java.util.Set.of("RS", "SS"), java.util.Set.of("None"), null, null);
        assertThat(options.getSummary()).isEqualTo("Choose either Racing or Sports tyres, not both.");
    }
}
