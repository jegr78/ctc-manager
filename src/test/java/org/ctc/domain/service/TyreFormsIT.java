package org.ctc.domain.service;

import java.util.Set;
import java.util.stream.Collectors;
import org.ctc.domain.model.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@WithMockUser(roles = "ADMIN")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_tyre_forms;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
class TyreFormsIT extends TyrePersistenceIT {
    @Autowired MockMvc mvc;

    @Test
    void given2027ExplicitOneMake_whenOpeningNativeEditor_thenOfferBothFamiliesAndOnlyDryMandatoryCompounds() throws Exception {
        // given / when
        var page = editor();
        // then
        assertThat(options(page, "availableTyres")).containsExactlyInAnyOrder("RS", "RM", "RH", "SS", "SM", "SH");
        assertThat(options(page, "mandatoryTyres")).as("no tyre is available yet").isEmpty();
    }

    @Test
    void givenSavedSingletonCategoryWithOneMakeInItsLabel_whenOpening_thenOfferOnlyRacing() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            var entry = entityManager.find(SeasonCarPoolEntry.class, payload.carPoolEntryId());
            var car = cars.findById(payload.carId()).orElseThrow(); car.setCategory(CarCategory.values()[0]);
            entry.setOneMakeCar(null);
            var clause = new SeasonCarPoolClause(); clause.setEntry(entry); clause.setCategory(car.getCategory()); entry.getClauses().add(clause);
            assertThat(entry.getMembers()).hasSize(1);
        });
        // when
        var page = editor();
        // then
        assertThat(options(page, "availableTyres")).containsExactlyInAnyOrder("RS", "RM", "RH");
        assertThat(options(page, "mandatoryTyres")).isEmpty();
    }

    @Test
    void givenPreviousRulesAndExplicitOneMake_whenOpening_thenKeepRacingOnly() throws Exception {
        // given
        rules.changeProfile(fixture.season().getId(), LobbyRulesProfile.CTC_2027, LobbyRulesProfile.LEGACY);
        // when
        var page = editor();
        // then
        assertThat(options(page, "availableTyres")).containsExactlyInAnyOrder("RS", "RM", "RH");
        assertThat(options(page, "mandatoryTyres")).isEmpty();
    }

    @Test
    void givenOnlyRacingHardSelected_whenSavingNativeInput_thenPersistAutomaticWetTyresAndLimitMandatoryChoices() throws Exception {
        // given
        // when
        mvc.perform(save(new String[]{"RH"}, "RH")).andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));
        // then
        tx.executeWithoutResult(status -> {
            var settings = entityManager.find(Race.class, fixture.race().getId()).getSettings();
            assertThat(settings.getAvailableTyres()).isEqualTo("RH, I, W");
            assertThat(settings.getMandatoryTyres()).isEqualTo("RH");
        });
        var page = editor();
        assertThat(options(page, "mandatoryTyres")).containsExactly("RH");
        assertThat(Jsoup.parse(page).select("#availableTyres input[checked]").eachAttr("value")).containsExactly("RH");
    }

    @Test
    void givenRacingAvailabilityAndSportsMandatory_whenSaving_thenRejectAndRetainTheInvalidValue() throws Exception {
        // given / when
        var response = mvc.perform(save(new String[]{"RS", "RM", "RH"}, "SS"))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("errorMessage")).andReturn();
        // then
        var page = mvc.perform(get("/admin/races/{id}/edit", fixture.race().getId()).flashAttrs(response.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(Jsoup.parse(page).select("#mandatoryTyres input[checked]").eachAttr("value")).containsExactly("SS");
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()).isNull());
    }

    @Test
    void givenRepeatedNativeFormValues_whenSavingSports_thenBindEveryCompoundAndReloadItsSelection() throws Exception {
        // given
        // when
        mvc.perform(save(new String[]{"SS", "SM", "SH"}, "SM"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/races?matchdayId=" + fixture.matchday().getId()))
                .andExpect(flash().attributeExists("successMessage"));
        // then
        tx.executeWithoutResult(status -> {
            var settings = entityManager.find(Race.class, fixture.race().getId()).getSettings();
            assertThat(settings.getAvailableTyres()).isEqualTo("SS, SM, SH");
            assertThat(settings.getMandatoryTyres()).isEqualTo("SM");
        });
        var page = editor();
        assertThat(Jsoup.parse(page).select("#availableTyres input[checked]").eachAttr("value"))
                .containsExactlyInAnyOrder("SS", "SM", "SH");
    }

    @Test
    void givenMixedNativeFamilyValues_whenSaving_thenRetainRejectedChoicesAndLeaveSettingsUnchanged() throws Exception {
        // given / when
        var response = mvc.perform(save(new String[]{"RS", "SS"}, "None"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/races/" + fixture.race().getId() + "/edit"))
                .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("family")))
                .andReturn();
        // then
        var page = mvc.perform(get("/admin/races/{id}/edit", fixture.race().getId()).flashAttrs(response.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(Jsoup.parse(page).select("#availableTyres input[checked]").eachAttr("value"))
                .containsExactlyInAnyOrder("RS", "SS");
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()).isNull());
    }

    @Test
    void givenUnknownMarkupInNativeValues_whenSaving_thenEscapeAndRetainTheRejectedValueWithoutCreatingSettings() throws Exception {
        // given
        String submitted = "<img src=x onerror=alert(1)>";
        // when
        var response = mvc.perform(save(new String[]{submitted}, "None"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/races/" + fixture.race().getId() + "/edit"))
                .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("tyre")))
                .andReturn();
        // then
        var page = mvc.perform(get("/admin/races/{id}/edit", fixture.race().getId()).flashAttrs(response.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var document = Jsoup.parse(page);
        assertThat(document.select("#availableTyres input[checked]").eachAttr("value")).containsExactly(submitted);
        assertThat(document.select("img[onerror]")).isEmpty();
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()).isNull());
    }

    @Test
    void givenRaceWithoutTyres_whenOpeningAndSaving_thenBothSayThatTheyAreStillOpen() throws Exception {
        // given / when
        var page = Jsoup.parse(editor());
        // then
        assertThat(page.select("#availableTyres input[checked]")).isEmpty();
        assertThat(page.select("#tyre-choice-status").text()).startsWith("No tyres chosen yet.");
        mvc.perform(save(new String[]{""}, "")).andExpect(flash().attribute("successMessage",
                org.hamcrest.Matchers.endsWith(". Still empty: Available Tyres, Mandatory Tyres")));
    }

    @Test
    void givenOlderUnknownTextWithoutAMandatoryTyre_whenSavingTheFormUnchanged_thenKeepTheText() throws Exception {
        // given
        seedNativeText("Test saved tyre wording", "None");
        var form = Jsoup.parse(editor());
        var available = form.select("#availableTyres input[checked]").eachAttr("value").toArray(String[]::new);
        var mandatory = form.select("#mandatoryTyres input[checked]").eachAttr("value").toArray(String[]::new);
        assertThat(mandatory).as("the form has no field for None").isEmpty();
        // when
        mvc.perform(save(available, mandatory)).andExpect(flash().attributeExists("successMessage"));
        // then
        tx.executeWithoutResult(status -> {
            var settings = entityManager.find(Race.class, fixture.race().getId()).getSettings();
            assertThat(settings.getAvailableTyres()).isEqualTo("Test saved tyre wording");
            assertThat(settings.getMandatoryTyres()).isEqualTo("None");
        });
    }

    @Test
    void givenTrackWithoutCar_whenSaving_thenTheMessageNamesTheCar() throws Exception {
        // given / when
        var request = save(new String[]{"RS"}, "").with(sent -> {
            sent.setParameter("carId", ""); sent.setParameter("carPoolEntryId", ""); return sent; });
        // then
        mvc.perform(request).andExpect(flash().attribute("successMessage", org.hamcrest.Matchers.endsWith(". Still empty: Car")));
    }

    @Test
    void givenNoPitStopValue_whenOpeningAndSaving_thenItIsZero() throws Exception {
        // given / when
        assertThat(Jsoup.parse(editor()).select("#numberOfRequiredPitStops").attr("value")).isEqualTo("0");
        var request = save(new String[]{"RS"}, "");
        mvc.perform(request.with(sent -> { sent.setParameter("numberOfRequiredPitStops", ""); return sent; }))
                .andExpect(flash().attributeExists("successMessage"));
        // then
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()
                .getNumberOfRequiredPitStops()).isZero());
    }

    @Test
    void givenAllRacingTyresAndNoneMandatory_whenSaving_thenStoreBothAndSummarizeThem() throws Exception {
        // given / when
        mvc.perform(save(new String[]{"RS", "RM", "RH"}, "")).andExpect(flash().attribute("successMessage",
                org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Still empty"))));
        // then
        tx.executeWithoutResult(status -> {
            var settings = entityManager.find(Race.class, fixture.race().getId()).getSettings();
            assertThat(settings.getAvailableTyres()).isEqualTo("RS, RM, RH, I, W");
            assertThat(settings.getMandatoryTyres()).isEqualTo("None");
        });
        assertThat(Jsoup.parse(editor()).select("#tyre-choice-status").text())
                .isEqualTo("Available: Racing Soft, Racing Medium, Racing Hard. Mandatory: none.");
    }

    private MockHttpServletRequestBuilder save(String[] available, String... mandatory) {
        return post("/admin/races/save").with(csrf()).param("id", fixture.race().getId().toString())
                .param("matchdayId", fixture.matchday().getId().toString()).param("homeTeamId", fixture.homeTeam().getId().toString())
                .param("awayTeamId", fixture.awayTeam().getId().toString()).param("trackId", payload.trackId().toString())
                .param("carId", payload.carId().toString()).param("carPoolEntryId", payload.carPoolEntryId().toString())
                .param("lobbyRulesProfile", payload.lobbyRulesProfile().name()).param("startType", payload.startType().name())
                .param("slipstream", payload.slipstream().name()).param("numberOfLaps", payload.laps().toString())
                .param("tyreWearMultiplier", payload.tyreWear().toString()).param("fuelConsumptionMultiplier", payload.fuelConsumption().toString())
                .param("refuelingSpeed", payload.refuelingSpeed().toString()).param("initialFuel", payload.initialFuel().settingsValue())
                .param("numberOfRequiredPitStops", payload.requiredPitStops().toString()).param("timeProgressionMode", payload.timeProgressionMode().name())
                .param("timeProgressionMultiplier", payload.timeProgressionMultiplier() == null ? "" : payload.timeProgressionMultiplier().toString())
                .param("weather", payload.weather()).param("timeOfDay", payload.timeOfDay()).param("availableTyres", available)
                .param("mandatoryTyres", mandatory).param("dateTime", java.time.LocalDateTime.ofInstant(fixture.race().getDateTime(), java.time.ZoneOffset.UTC).toString());
    }

    private String editor() throws Exception {
        tx.executeWithoutResult(status -> {
            var race = entityManager.find(Race.class, fixture.race().getId());
            race.setCar(cars.findById(payload.carId()).orElseThrow());
            race.setCarPoolEntry(entityManager.find(SeasonCarPoolEntry.class, payload.carPoolEntryId()));
        });
        return mvc.perform(get("/admin/races/{id}/edit", fixture.race().getId())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static Set<String> options(String page, String field) {
        return Jsoup.parse(page).select("#" + field + " input[type=checkbox]").stream().map(option -> option.attr("value"))
                .filter(value -> !value.isEmpty()).collect(Collectors.toSet());
    }
}
