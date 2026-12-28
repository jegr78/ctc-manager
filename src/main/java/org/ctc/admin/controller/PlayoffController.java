package org.ctc.admin.controller;

import jakarta.validation.Valid;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.BroadcastForm;
import org.ctc.admin.dto.PlayoffForm;
import org.ctc.admin.dto.SeedForm;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.admin.service.LiveLinkAdminService;
import org.ctc.admin.service.RecordedIncidentAdminService;
import org.ctc.admin.service.PlayoffRoundResultsGraphicService;
import org.ctc.admin.service.SeedGraphicsService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.SideChanges;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@Slf4j
@Controller
@RequestMapping("/admin/playoffs")
@RequiredArgsConstructor
public class PlayoffController {

    private final PlayoffService playoffService;
    private final org.ctc.racecast.RacecastEventService racecastEvents;
    private final org.ctc.trailer.TrailerViewService trailerViews;
    private final PlayoffSeedingService playoffSeedingService;
    private final BroadcastGraphicService broadcastGraphics;
    private final PlayoffRoundResultsGraphicService roundResultsGraphicService;
    private final LiveLinkAdminService liveLinks;
    private final HomeSideSwapService homeSides;
    private final RecordedIncidentAdminService recordedIncidents;
    private final SeedGraphicsService seedGraphics;

    @GetMapping
    public String list(@RequestParam(required = false) UUID seasonId, Model model) {
        return bracketPage(playoffService.getPlayoffListData(seasonId), model);
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable UUID id, Model model) {
        return bracketPage(playoffService.getPlayoffDetailData(id), model);
    }

    private String bracketPage(PlayoffService.PlayoffListData data, Model model) {
        model.addAttribute("seasons", data.allSeasons());
        model.addAttribute("hasPlayoff", data.hasPlayoff());
        if (data.selectedSeasonId() != null) {
            model.addAttribute("selectedSeasonId", data.selectedSeasonId());
        }
        if (data.playoff() != null) {
            model.addAttribute("playoff", data.playoff());
            model.addAttribute("brackets", data.brackets());
            model.addAttribute("bracket", data.bracketView());
            model.addAttribute("semifinalLosersMatch", data.semifinalLosersMatch());
            model.addAttribute("missingPlacementMatches", data.missingPlacementMatches());
            model.addAttribute("bracketSize", data.bracketSize());
            model.addAttribute("rounds", data.roundsWithMatch());
            model.addAttribute("roundTrailers", trailerViews.forPlayoff(data.playoff()));
        }
        return "admin/playoff-bracket";
    }

    @PostMapping("/{id}/placement-matches")
    public String addPlacementMatches(@PathVariable UUID id, @RequestParam PlacementMatches placementMatches,
                                      RedirectAttributes redirectAttributes) {
        try {
            playoffService.addPlacementMatches(id, placementMatches);
            redirectAttributes.addFlashAttribute("successMessage", "Placement matches added");
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:" + playoffService.bracketPath(id);
    }

    @PostMapping("/{id}/size")
    public String resize(@PathVariable UUID id, @RequestParam int numberOfTeams, @RequestParam PlacementMatches placementMatches,
                         RedirectAttributes redirectAttributes) {
        try {
            boolean changed = playoffService.resize(id, numberOfTeams, placementMatches);
            redirectAttributes.addFlashAttribute("successMessage", changed ? "Bracket changed" : "The bracket already has this size");
        } catch (BusinessRuleException | IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:" + playoffService.bracketPath(id);
    }

    @GetMapping("/new")
    public String create(@RequestParam(required = false) UUID seasonId, Model model) {
        var form = new PlayoffForm();
        form.setPlacementMatches(PlacementMatches.ALL);
        if (seasonId != null) {
            form.setSeasonId(seasonId);
        }
        var data = playoffService.getPlayoffListData(null);
        model.addAttribute("playoffForm", form);
        model.addAttribute("seasons", data.allSeasons());
        return "admin/playoff-form";
    }

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute("playoffForm") PlayoffForm form, BindingResult bindingResult,
                       Model model, RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            var data = playoffService.getPlayoffListData(null);
            model.addAttribute("seasons", data.allSeasons());
            return "admin/playoff-form";
        }
        try {
            var playoff = playoffService.createPlayoff(
                    form.getSeasonId(), form.getName(), form.getNumberOfTeams(), form.getPlacementMatches(),
                    form.getStartDate(), form.getEndDate(), form.getEventDurationMinutes(), false);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Playoff created: " + playoff.getName());
            return "redirect:/admin/playoffs?seasonId=" + form.getSeasonId();
        } catch (IllegalArgumentException | IllegalStateException | BusinessRuleException e) {
            log.warn("Error creating playoff: {}", e.getMessage());
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
            return "redirect:/admin/playoffs/new?seasonId=" + form.getSeasonId();
        }
    }

    /**
     * Returns 410 Gone for the legacy add-season / remove-season URLs. These
     * endpoints were removed in v1.9 when the Season → SeasonPhase → Playoff
     * model replaced the M:N playoff_seasons join. Old bookmarks land here with
     * a user-meaningful message instead of falling through to a generic 5xx.
     */
    @PostMapping({"/{id}/add-season", "/{id}/remove-season"})
    public ModelAndView retiredPlayoffSeasonEndpoint(@PathVariable UUID id) {
        log.info("Retired playoff-season endpoint hit for playoff {} — returning 410 Gone", id);
        var mav = new ModelAndView("admin/error");
        mav.setStatus(HttpStatus.GONE);
        mav.addObject("status", HttpStatus.GONE.value());
        mav.addObject("error", "Endpoint Retired");
        mav.addObject("message",
                "This endpoint was retired in v1.9. Playoff seasons are now managed via the Phase tabs on the Season detail page.");
        mav.addObject("showDetails", false);
        return mav;
    }

    @PostMapping("/round/{roundId}/set-legs")
    public String setRoundLegs(@PathVariable UUID roundId, @RequestParam int bestOfLegs,
                               RedirectAttributes redirectAttributes) {
        var round = playoffService.setRoundLegs(roundId, bestOfLegs);
        redirectAttributes.addFlashAttribute("successMessage",
                round.getLabel() + ": " + bestOfLegs + " Race(s)");
        return "redirect:" + playoffService.bracketPathForRound(roundId);
    }

    @GetMapping("/{id}/seed")
    public String seed(@PathVariable UUID id, Model model) {
        var data = playoffSeedingService.getSeedingData(id);
        var form = seedForm(id, data);
        if (model.getAttribute("seedForm") instanceof SeedForm rejected) form.restore(rejected, data.seedingFrozen());
        model.addAttribute("seedForm", form);
        model.addAttribute("playoff", data.playoff());
        model.addAttribute("bracket", data.bracketView());
        model.addAttribute("bracketUrl", playoffService.bracketPath(id));
        model.addAttribute("firstRound", data.firstRound());
        model.addAttribute("teams", data.teams());
        model.addAttribute("seededTeamIds", data.seededTeamIds());
        model.addAttribute("seedingFrozen", data.seedingFrozen());
        model.addAttribute("regularPlaces", data.regularPlaces());
        model.addAttribute("suggestsNumbers", data.suggestsNumbers());
        model.addAttribute("canSuggest", data.canSuggest());
        model.addAttribute("highestSeed", PlayoffSeedingService.HIGHEST_SEED);
        model.addAttribute("storedGraphics", seedGraphics.stored(id));
        return "admin/playoff-seed";
    }

    private static SeedForm seedForm(UUID playoffId, PlayoffSeedingService.SeedingData data) {
        var form = new SeedForm();
        form.setPlayoffId(playoffId);
        for (var matchup : data.firstRound().getMatchups()) {
            for (int slot = 1; slot <= 2; slot++) {
                var team = slot == 1 ? matchup.getTeam1() : matchup.getTeam2();
                var entry = new SeedForm.SeedEntry();
                entry.setMatchupId(matchup.getId());
                entry.setSlot(slot);
                if (team != null) {
                    entry.setTeamId(team.getId());
                    entry.setSeedNumber(data.seedNumber(team.getId()));
                }
                form.getSeeds().add(entry);
            }
        }
        return form;
    }

    @PostMapping("/{id}/auto-seed")
    public String autoSeed(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            var sides = playoffSeedingService.autoSeedBracket(id);
            redirectAttributes.addFlashAttribute("successMessage", "Bracket auto-seeded" + sides.sentences());
        } catch (IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/playoffs/" + id + "/seed";
    }

    @PostMapping("/{id}/seed")
    public String saveSeed(@PathVariable UUID id, @ModelAttribute SeedForm form, BindingResult binding,
                           RedirectAttributes redirectAttributes) {
        if (binding.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", unreadable(binding.getFieldError()));
            redirectAttributes.addFlashAttribute("seedForm", form);
            return "redirect:/admin/playoffs/" + id + "/seed";
        }
        var seeds = form.getSeeds().stream()
                .map(e -> new PlayoffSeedingService.SeedEntry(e.getMatchupId(), e.getSlot(), e.getTeamId(), e.getSeedNumber()))
                .toList();
        try {
            var sides = playoffSeedingService.saveSeed(id, seeds);
            redirectAttributes.addFlashAttribute("successMessage", "Seeding saved" + sides.sentences() + seedGraphics.sentence(id));
        } catch (IllegalArgumentException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
            redirectAttributes.addFlashAttribute("seedForm", form);
            return "redirect:/admin/playoffs/" + id + "/seed";
        }
        return "redirect:" + playoffService.bracketPath(id);
    }

    private static String unreadable(FieldError error) {
        return error != null && error.getField().endsWith("seedNumber")
                ? "Seed number " + error.getRejectedValue() + " is not between 1 and " + PlayoffSeedingService.HIGHEST_SEED
                : "The seeding form could not be read. Open the page again";
    }

    @GetMapping("/matchup/{matchupId}")
    public String matchupDetail(@PathVariable UUID matchupId, Model model) {
        var data = playoffService.getMatchupDetail(matchupId);
        var form = new BroadcastForm();
        form.setStreamLink(data.matchup().getStreamLink());
        form.setStreamer(data.matchup().getStreamer());
        model.addAttribute("broadcastForm", form);
        return matchupPage(matchupId, data, model);
    }

    private String matchupPage(UUID matchupId, PlayoffService.MatchupDetailData data, Model model) {
        model.addAttribute("incidentSection", recordedIncidents.forMatchup(matchupId));
        model.addAttribute("matchup", data.matchup());
        model.addAttribute("legs", data.legs());
        model.addAttribute("raceLabels", data.raceLabels());
        model.addAttribute("playoff", data.playoff());
        model.addAttribute("bracketUrl", playoffService.bracketPathForMatchup(matchupId));
        model.addAttribute("byeAllowed", data.byeAllowed());
        model.addAttribute("walkoverAllowed", data.walkoverAllowed());
        model.addAttribute("notPlayedAllowed", data.notPlayedAllowed());
        model.addAttribute("matchupStatus", data.status());
        model.addAttribute("homeSide", data.homeSide());
        model.addAttribute("swapHomeUrl", "/admin/playoffs/matchup/" + matchupId + "/swap-home");
        model.addAttribute("keepHomeUrl", "/admin/playoffs/matchup/" + matchupId + "/keep-home");
        var racecastReference = racecastEvents.referenceForPlayoffMatchup(matchupId);
        model.addAttribute("liveAvailable", racecastReference.isPresent());
        racecastReference.ifPresent(reference -> {
            model.addAttribute("racecastReference", reference);
            model.addAttribute("liveLink", liveLinks.forReference(reference,
                    ServletUriComponentsBuilder.fromCurrentContextPath().toUriString()));
        });
        return "admin/playoff-matchup";
    }

    @PostMapping("/matchup/{matchupId}/broadcast")
    public String saveBroadcast(@PathVariable UUID matchupId, @Valid @ModelAttribute("broadcastForm") BroadcastForm form,
                                BindingResult result, Model model, RedirectAttributes redirectAttributes) {
        if (!result.hasFieldErrors("streamLink") && !playoffService.acceptsStreamLink(matchupId, form.getStreamLink())) {
            result.rejectValue("streamLink", "invalid", Broadcast.rejection(form.getStreamLink()));
        }
        if (result.hasErrors()) {
            return matchupPage(matchupId, playoffService.getMatchupDetail(matchupId), model);
        }
        playoffService.updateBroadcast(matchupId, form.getStreamLink(), form.getStreamer());
        redirectAttributes.addFlashAttribute("successMessage", "Broadcast saved");
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/swap-home")
    public String swapHome(@PathVariable UUID matchupId, @RequestParam UUID expectedHome, RedirectAttributes redirectAttributes) {
        try {
            redirectAttributes.addFlashAttribute("successMessage", homeSides.swapMatchup(matchupId, expectedHome).message());
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/keep-home")
    public String keepHome(@PathVariable UUID matchupId, @RequestParam UUID expectedHome, RedirectAttributes redirectAttributes) {
        try {
            redirectAttributes.addFlashAttribute("successMessage", homeSides.confirmMatchup(matchupId, expectedHome));
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/add-race")
    public String addRace(@PathVariable UUID matchupId, RedirectAttributes redirectAttributes) {
        try {
            playoffService.addRaceToMatchup(matchupId, null, null, null);
            redirectAttributes.addFlashAttribute("successMessage", "Race added");
        } catch (IllegalStateException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/determine-winner")
    public String determineWinner(@PathVariable UUID matchupId, RedirectAttributes redirectAttributes) {
        try {
            playoffService.determineWinner(matchupId);
            var data = playoffService.getMatchupDetail(matchupId);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Winner: " + data.matchup().getWinner().getShortName());
            return "redirect:" + playoffService.bracketPathForMatchup(matchupId);
        } catch (IllegalStateException | EntityNotFoundException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
            return "redirect:/admin/playoffs/matchup/" + matchupId;
        }
    }

    @PostMapping("/matchup/{matchupId}/set-winner")
    public String setWinnerManually(@PathVariable UUID matchupId,
                                    @RequestParam UUID winnerTeamId,
                                    @RequestParam(required = false) String reason,
                                    RedirectAttributes redirectAttributes) {
        try {
            playoffService.setWinnerManually(matchupId, winnerTeamId, reason);
            var data = playoffService.getMatchupDetail(matchupId);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Winner set manually: " + data.matchup().getWinner().getShortName());
            return "redirect:" + playoffService.bracketPathForMatchup(matchupId);
        } catch (EntityNotFoundException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
            return "redirect:/admin/playoffs/matchup/" + matchupId;
        }
    }

    @PostMapping("/matchup/{matchupId}/bye")
    public String declareBye(@PathVariable UUID matchupId, RedirectAttributes redirectAttributes) {
        try {
            playoffService.declareBye(matchupId);
            redirectAttributes.addFlashAttribute("successMessage", "Matchup decided as a bye");
        } catch (EntityNotFoundException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/walkover")
    public String declareWalkover(@PathVariable UUID matchupId,
                                  @RequestParam UUID forfeitingTeamId,
                                  @RequestParam(required = false) String reason,
                                  RedirectAttributes redirectAttributes) {
        try {
            playoffService.declareWalkover(matchupId, forfeitingTeamId, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Matchup decided by walkover");
        } catch (EntityNotFoundException | IllegalArgumentException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/not-played")
    public String declareNotPlayed(@PathVariable UUID matchupId, @RequestParam(required = false) String reason,
                                   RedirectAttributes redirectAttributes) {
        try {
            playoffService.declareNotPlayed(matchupId, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Match marked as not played, both teams share the place");
        } catch (EntityNotFoundException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/matchup/{matchupId}/reopen")
    public String reopen(@PathVariable UUID matchupId, @RequestParam(required = false) String reason,
                         RedirectAttributes redirectAttributes) {
        try {
            var withoutBroadcast = playoffService.reopen(matchupId, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Matchup reopened for a new decision" + SideChanges.withoutBroadcast(withoutBroadcast));
        } catch (EntityNotFoundException | IllegalStateException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error: " + e.getMessage());
        }
        return "redirect:/admin/playoffs/matchup/" + matchupId;
    }

    @PostMapping("/round/{roundId}/download-overview")
    public ResponseEntity<byte[]> downloadRoundOverview(@PathVariable UUID roundId) throws GraphicRenderException {
        try {
            PlayoffRound round = playoffService.findRoundById(roundId);
            byte[] png = broadcastGraphics.roundOverview(round);
            return buildPngResponse(png, round.getLabel(), "overview");
        } catch (GraphicRenderException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate overview graphic for playoff round {}", roundId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/round/{roundId}/download-schedule")
    public ResponseEntity<byte[]> downloadRoundSchedule(@PathVariable UUID roundId) throws GraphicRenderException {
        try {
            PlayoffRound round = playoffService.findRoundById(roundId);
            byte[] png = broadcastGraphics.roundSchedule(round);
            return buildPngResponse(png, round.getLabel(), "schedule");
        } catch (GraphicRenderException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate schedule graphic for playoff round {}", roundId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/round/{roundId}/download-results")
    public ResponseEntity<byte[]> downloadRoundResults(@PathVariable UUID roundId) throws GraphicRenderException {
        try {
            PlayoffRound round = playoffService.findRoundById(roundId);
            byte[] png = roundResultsGraphicService.generateResults(round);
            return buildPngResponse(png, round.getLabel(), "results");
        } catch (GraphicRenderException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate results graphic for playoff round {}", roundId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    private ResponseEntity<byte[]> buildPngResponse(byte[] png, String label, String type) {
        String filename = label.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + type + ".png";
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .body(png);
    }
}
