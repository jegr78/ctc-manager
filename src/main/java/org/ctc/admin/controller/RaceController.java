package org.ctc.admin.controller;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.MatchPreviewPreFlightResult;
import org.ctc.admin.dto.RaceForm;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.admin.service.LiveLinkAdminService;
import org.ctc.admin.service.LiveResultPrefillService;
import org.ctc.admin.service.ManagerIdentity;
import org.ctc.admin.service.RaceGraphicService;
import org.ctc.admin.service.RacecastReviewService;
import org.ctc.admin.service.RecordedIncidentAdminService;
import org.ctc.dataimport.exception.AuthGoogleApiException;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.NotFoundGoogleApiException;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.discord.service.DiscordPostListService;
import org.ctc.discord.service.DiscordPostService;
import org.ctc.discord.web.DiscordErrorFlash;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Race;
import org.ctc.domain.service.MatchGroupService;
import org.ctc.domain.service.MatchdayGroup;
import org.ctc.domain.service.RaceAttachmentService;
import org.ctc.domain.service.RaceCalendarService;
import org.ctc.domain.service.RaceFormDataService;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.RacecastResultService;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/races")
@RequiredArgsConstructor
public class RaceController {

	private final RaceService raceService;
	private final RaceFormDataService raceFormDataService;
	private final MatchGroupService matchGroups;
	private final RaceCalendarService raceCalendarService;
	private final RaceAttachmentService raceAttachmentService;
	private final RaceGraphicService raceGraphicService;
	private final DiscordPostService discordPostService;
	private final DiscordPostListService discordPosts;
	private final DiscordGlobalConfigService discordGlobalConfigService;
	private final RacecastResultService racecastResults;
	private final RacecastReviewService racecastReviews;
	private final LiveResultPrefillService liveResultPrefill;
	private final LiveLinkAdminService liveLinks;
	private final ManagerIdentity managers;
	private final RecordedIncidentAdminService recordedIncidents;

	@GetMapping
	public String list(@RequestParam(required = false) UUID matchdayId,
	                   @RequestParam(required = false) UUID seasonId,
	                   Model model) {
		var data = raceService.getRaceListData(matchdayId, seasonId);
		model.addAttribute("races", data.races());
		model.addAttribute("raceGroups", matchGroups.raceGroupNames(data.races()));
        model.addAttribute("raceCarPresentations", data.carPresentations());
		model.addAttribute("raceScores", data.raceScores());
		model.addAttribute("matchday", data.matchday());
		model.addAttribute("selectedSeasonId", data.selectedSeasonId());
		model.addAttribute("seasons", data.seasons());
		return "admin/races";
	}

	@GetMapping("/{id}")
	public String detail(@PathVariable UUID id, Model model) {
		var data = raceService.getRaceDetailData(id);
		model.addAttribute("race", data.race());
        model.addAttribute("carPresentation", data.carPresentation());
		model.addAttribute("homeTotal", data.homeTotal());
		model.addAttribute("awayTotal", data.awayTotal());
		model.addAttribute("homeTieBreakWinner", data.homeTieBreakWinner());
		model.addAttribute("awayTieBreakWinner", data.awayTieBreakWinner());
        model.addAttribute("penaltyTotals", data.penaltyTotals());
		model.addAttribute("driverTeamMap", data.driverTeamMap());
		model.addAttribute("guestDriverMap", data.guestDriverMap());
		model.addAttribute("driverPsnIds", data.driverPsnIds());
		model.addAttribute("canGenerateLineup", data.canGenerateLineup());
		model.addAttribute("lineupMissing", data.lineupMissing());
		model.addAttribute("cardsMissing", data.cardsMissing());
		model.addAttribute("lineupExists", data.lineupExists());
		model.addAttribute("canGenerateResults", data.canGenerateResults());
		model.addAttribute("resultsMissing", data.resultsMissing());
		model.addAttribute("resultsExist", data.resultsExist());
		model.addAttribute("canGenerateProvisional", data.canGenerateProvisional());
		model.addAttribute("provisionalExists", data.provisionalExists());
		model.addAttribute("canGenerateSettings", data.canGenerateSettings());
		model.addAttribute("settingsMissing", data.settingsMissing());
		model.addAttribute("settingsExist", data.settingsExist());
		model.addAttribute("canGenerateLobbySettings", data.canGenerateLobbySettings());
		model.addAttribute("lobbySettingsMissing", data.lobbySettingsMissing());
		model.addAttribute("lobbySettingsExist", data.lobbySettingsExist());
		model.addAttribute("canGenerateOverlay", data.canGenerateOverlay());
		model.addAttribute("overlayExists", data.overlayExists());
		model.addAttribute("calendarAvailable", data.calendarAvailable());
		model.addAttribute("hasCalendarEvent", data.hasCalendarEvent());
		model.addAttribute("canCreateCalendarEvent", data.canCreateCalendarEvent());
		model.addAttribute("liveAvailable", liveLinks.available(id));
		model.addAttribute("incidentSection", recordedIncidents.forRace(id));
		populateRaceForumPostModel(model, data.race());
		model.addAttribute("pageTitle",
				"Race: " + data.race().getHomeTeam().getShortName() + " vs " + data.race().awayLabel());
		return "admin/race-detail";
	}

	private void populateRaceForumPostModel(Model model, Race race) {
		DiscordGlobalConfig config = discordGlobalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult preFlight = discordPostService.canPostRaceResultToForum(race, config);
		model.addAttribute("canPostRaceResultToForum", preFlight.canPost());
		model.addAttribute("forumPostDisabledReason", preFlight.disabledReason());
		model.addAttribute("raceResultsForumPost", discordPosts.findRaceResultForumPost(race, config).orElse(null));
	}

	@PostMapping("/{id}/post-race-result-to-forum")
	public String postRaceResultToForum(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		Race race = raceService.getRaceDetailData(id).race();
		try {
			discordPostService.postRaceResultToForumThread(race);
			redirectAttributes.addFlashAttribute("successMessage", "Race result posted to forum-thread.");
		} catch (BusinessRuleException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Post race result to forum");
		} catch (DiscordApiException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Post race result to forum");
		}
		return "redirect:/admin/races/" + id;
	}

    @GetMapping("/new")
    public String create(@RequestParam(required = false) UUID matchdayId, Model model) {
        var submitted = (RaceForm) model.asMap().get("raceForm");
        var data = submitted == null ? raceFormDataService.getNewRaceFormData(matchdayId) : submittedChoices(submitted);
        model.addAttribute("pageTitle", "New Race");
        populateForm(model, data);
        return "admin/race-form";
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        var submitted = (RaceForm) model.asMap().get("raceForm");
        var data = submitted == null ? raceFormDataService.getRaceFormData(id) : submittedChoices(submitted);
        model.addAttribute("pageTitle", "Edit Race");
        populateForm(model, data);
        return "admin/race-form";
    }

    private RaceService.RaceFormData submittedChoices(RaceForm form) {
        return raceFormDataService.getSubmittedRaceFormData(form.getMatchdayId(), form.getHomeTeamId(), form.getId(),
                form.getCarPoolEntryId(), form.getCarId(), form.getTrackId());
    }

    private void populateForm(Model model, RaceService.RaceFormData data) {
        if (!model.containsAttribute("raceForm")) model.addAttribute("raceForm", toRaceForm(data.data()));
        model.addAttribute("matchdayGroups", MatchdayGroup.of(data.matchdays()));
        model.addAttribute("teams", data.teams());
        model.addAttribute("seasonCars", data.seasonCars());
        model.addAttribute("seasonTracks", data.seasonTracks());
        model.addAttribute("usedCarIds", data.usedCarIds());
        model.addAttribute("usedTrackIds", data.usedTrackIds());
        model.addAttribute("outOfPoolCar", data.outOfPoolCar());
        model.addAttribute("outOfPoolTrack", data.outOfPoolTrack());
        model.addAttribute("unavailableTrack", data.unavailableTrack());
        model.addAttribute("carSelection", data.carSelection());
        var rulesForm = (RaceForm) model.asMap().get("raceForm");
        if (Boolean.TRUE.equals(model.asMap().get("refreshLobbyRules"))) rulesForm.setLobbyRulesProfile(data.data().lobbyRulesProfile());
        var profile = rulesForm.getLobbyRulesProfile();
        model.addAttribute("awayTeamRequired", raceFormDataService.needsAwayTeam(rulesForm.getId()));
        rulesForm.setDistanceUnit(data.distanceUnit(rulesForm.getMatchdayId()));
        model.addAttribute("distanceLabel", rulesForm.getDistanceUnit().getFieldLabel());
        model.addAttribute("startTypes", profile == null ? java.util.List.of() : profile.getStartTypes());
        model.addAttribute("slipstreams", profile == null ? java.util.List.of() : profile.getSlipstreams());
        model.addAttribute("loadedRulesLabel", profile == null ? "Reload season rules" : profile.getLabel());
        model.addAttribute("loadedFlagRules", profile == null ? "Unknown" : profile.getFlagRules());
        model.addAttribute("tyreForm", org.ctc.domain.service.RaceTyreFormChoices.from(profile, data.carSelection(),
                rulesForm.getCarPoolEntryId(), rulesForm.getAvailableTyres(), rulesForm.getMandatoryTyres()));
    }

	@GetMapping("/{id}/results")
	public String results(@PathVariable UUID id, @RequestParam(required = false) UUID draft,
						 @RequestParam(required = false) Boolean live, Model model) {
		var data = raceFormDataService.getResultsFormData(id);
		var form = toRaceForm(data.data());
		var rejected = model.getAttribute("raceForm") instanceof RaceForm submitted ? submitted : null;
		if (draft != null) {
			var prefill = racecastReviews.prefill(id, draft, form.getResults());
			prefill.ifPresent(open -> {
				form.setResults(new ArrayList<>(open.rows()));
				model.addAttribute("racecastReview", open.review());
				if (rejected == null) model.addAttribute("racecastRevision", open.review().revision());
				model.addAttribute("racecastNotes", open.notes());
			});
			if (prefill.isEmpty()) model.addAttribute("errorMessage", "This racecast draft is no longer open.");
		} else if (Boolean.TRUE.equals(live)) {
			var prefill = liveResultPrefill.prefill(id, form.getResults());
			prefill.ifPresent(open -> {
				form.setResults(new ArrayList<>(open.rows()));
				model.addAttribute("livePrefill", true);
				model.addAttribute("liveNotes", open.notes());
			});
			if (prefill.isEmpty()) model.addAttribute("errorMessage", "There are no live positions for this race.");
		}
		model.addAttribute("resultStatuses", data.resultStatuses());
		var shown = rejected == null ? form : rejected;
		model.addAttribute("raceForm", shown);
		model.addAttribute("race", data.race());
        model.addAttribute("carPresentation", data.carPresentation());
		model.addAttribute("raceScoring", data.raceScoring());
		model.addAttribute("lineupMissing", data.lineupMissing());
		model.addAttribute("driversWithoutResult", data.namesWithoutResult(shown.getResults().stream().map(RaceResultForm::getDriverId).toList()));
		return "admin/race-results";
	}

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute RaceForm form, BindingResult binding, RedirectAttributes redirectAttributes) {
        if (form.getAwayTeamId() == null && !binding.hasFieldErrors("awayTeamId") && raceFormDataService.needsAwayTeam(form.getId())) {
            binding.rejectValue("awayTeamId", "NotNull", "Choose an away team.");
        }
        if (binding.hasErrors()) return rejectedForm(form, binding, "Check the highlighted fields.", redirectAttributes);
        try {
            raceFormDataService.requireDistanceUnit(form.getMatchdayId(), form.getNumberOfLaps(), form.getDistanceUnit());
            var result = raceService.saveRace(form.getId(), form.getMatchdayId(), form.getHomeTeamId(), form.getAwayTeamId(),
                    form.getTrackId(), form.getCarId(), form.startInstant(), form.getNumberOfLaps(), form.getTyreWearMultiplier(),
                    form.getFuelConsumptionMultiplier(), form.getRefuelingSpeed(), form.getInitialFuel(), form.getNumberOfRequiredPitStops(),
                    form.getTimeProgressionMode(), form.getTimeProgressionMultiplier(), form.getWeather(),
                    form.getTimeOfDay(), form.getAvailableTyres(), form.getMandatoryTyres(), form.getCarPoolEntryId(),
                    form.getLobbyRulesProfile(), form.getStartType(), form.getSlipstream(), form.getLoadedHomeTeamId());
            if (!result.success()) return rejectedForm(form, binding, result.message(), redirectAttributes);
            redirectAttributes.addFlashAttribute("successMessage", result.message());
            return "redirect:/admin/races?matchdayId=" + result.matchdayId();
        } catch (BusinessRuleException ex) {
            return rejectedForm(form, binding, ex.getMessage(), redirectAttributes);
        }
    }

    @PostMapping("/refresh-choices")
    public String refreshChoices(@ModelAttribute RaceForm form, BindingResult binding, RedirectAttributes redirectAttributes) {
        preserveForm(form, binding, redirectAttributes);
        if (!binding.hasErrors()) redirectAttributes.addFlashAttribute("refreshLobbyRules", true);
        if (binding.hasErrors()) redirectAttributes.addFlashAttribute("errorMessage", "Check the highlighted fields.");
        else redirectAttributes.addFlashAttribute("successMessage", "Choices refreshed. Save the race when ready.");
        return formRedirect(form);
    }

    private String rejectedForm(RaceForm form, BindingResult binding, String message, RedirectAttributes redirectAttributes) {
        if (!binding.hasErrors()) binding.reject("race.selection", message);
        preserveForm(form, binding, redirectAttributes);
        redirectAttributes.addFlashAttribute("errorMessage", message);
        return formRedirect(form);
    }

    private void preserveForm(RaceForm form, BindingResult binding, RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("raceForm", form);
        redirectAttributes.addFlashAttribute(BindingResult.MODEL_KEY_PREFIX + "raceForm", binding);
    }

    private String formRedirect(RaceForm form) {
        return "redirect:/admin/races/" + (form.getId() != null ? form.getId() + "/edit"
                : form.getMatchdayId() != null ? "new?matchdayId=" + form.getMatchdayId() : "new");
    }

	@PostMapping("/{id}/results")
	public String saveResults(@PathVariable UUID id, @ModelAttribute RaceForm form, BindingResult binding,
	                          @RequestParam(required = false) UUID racecastDraft,
	                          @RequestParam(required = false) Integer racecastRevision,
	                          Principal principal, RedirectAttributes redirectAttributes) {
		var resultData = form.getResults().stream()
				.map(rf -> new RaceService.RaceResultData(
						rf.getDriverId(), rf.getDriverPsnId(), rf.getTeamShortName(),
						rf.getPosition(), rf.getQualiPosition(), rf.isFastestLap(),
						rf.getOutcome(), rf.isRacePoints(), rf.getReason()))
				.toList();
		try {
			if (binding.hasErrors()) throw new BusinessRuleException("Enter a number for every position");
			redirectAttributes.addFlashAttribute("successMessage", racecastDraft == null
					? raceService.saveResults(id, resultData, managers.of(principal))
					: racecastResults.confirm(id, racecastDraft, racecastRevision == null ? -1 : racecastRevision, resultData,
							managers.of(principal)));
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
			redirectAttributes.addFlashAttribute("raceForm", form);
			if (racecastDraft != null) {
				redirectAttributes.addFlashAttribute("racecastRevision", racecastRevision);
				return "redirect:/admin/races/" + id + "/results?draft=" + racecastDraft;
			}
		}
		return "redirect:/admin/races/" + id + "/results";
	}

	@PostMapping("/{id}/quick-score")
	public String quickScore(@PathVariable UUID id,
	                         @RequestParam int homeScore,
	                         @RequestParam int awayScore,
	                         @RequestParam UUID expectedHome,
	                         @RequestParam(required = false) String returnUrl,
	                         RedirectAttributes redirectAttributes) {
		try {
			redirectAttributes.addFlashAttribute("successMessage", raceService.quickScore(id, homeScore, awayScore, expectedHome));
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		String safeUrl = returnUrl != null && returnUrl.startsWith("/") && !returnUrl.startsWith("//")
				? returnUrl : "/admin/races";
		return "redirect:" + safeUrl;
	}

	@PostMapping("/{id}/attachments/upload")
	public String uploadAttachment(@PathVariable UUID id,
	                               @RequestParam("file") MultipartFile file,
	                               RedirectAttributes redirectAttributes) {
		try {
			String filename = raceAttachmentService.uploadAttachment(id, file);
			redirectAttributes.addFlashAttribute("successMessage", "File uploaded: " + filename);
		} catch (RuntimeException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/races/" + id;
	}

	@PostMapping("/{id}/attachments/link")
	public String addLink(@PathVariable UUID id,
	                      @RequestParam String name,
	                      @RequestParam String url,
	                      RedirectAttributes redirectAttributes) {
		try {
			String linkName = raceAttachmentService.addLink(id, name, url);
			redirectAttributes.addFlashAttribute("successMessage", "Link added: " + linkName);
		} catch (IllegalArgumentException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/races/" + id;
	}

	@PostMapping("/attachments/{attachmentId}/delete")
	public String deleteAttachment(@PathVariable UUID attachmentId, RedirectAttributes redirectAttributes) {
		UUID raceId = raceAttachmentService.deleteAttachment(attachmentId);
		redirectAttributes.addFlashAttribute("successMessage", "Attachment deleted");
		return "redirect:/admin/races/" + raceId;
	}

	@PostMapping("/{id}/create-calendar-event")
	public String createCalendarEvent(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		try {
			raceCalendarService.createOrUpdateCalendarEvent(id);
			redirectAttributes.addFlashAttribute("successMessage", "Calendar event saved");
		} catch (AuthGoogleApiException e) {
			log.error("Google Calendar authentication failed for race {}", id, e);
			redirectAttributes.addFlashAttribute("errorMessage", "Authentication problem — re-link Google account");
			redirectAttributes.addFlashAttribute("errorCategory", "AUTH");
		} catch (NotFoundGoogleApiException e) {
			log.error("Google Calendar not found for race {}", id, e);
			redirectAttributes.addFlashAttribute("errorMessage", "Calendar not found — check the calendar ID configuration");
			redirectAttributes.addFlashAttribute("errorCategory", "NOT_FOUND");
		} catch (PermissionGoogleApiException e) {
			log.error("Permission denied on Google Calendar for race {}", id, e);
			redirectAttributes.addFlashAttribute("errorMessage", "Access denied — share the calendar with the service account");
			redirectAttributes.addFlashAttribute("errorCategory", "PERMISSION");
		} catch (TransientGoogleApiException e) {
			log.warn("Transient Google Calendar failure for race {}", id, e);
			redirectAttributes.addFlashAttribute("errorMessage", "Connection problem — retry");
			redirectAttributes.addFlashAttribute("errorCategory", "TRANSIENT");
		} catch (GoogleApiException e) {
			// Defensive catch on the sealed base — unreachable at runtime (the 4
			// permits above are exhaustive) but required by javac.
			log.error("Unexpected GoogleApiException subtype for race {}", id, e);
			redirectAttributes.addFlashAttribute("errorMessage", "Connection problem — retry");
			redirectAttributes.addFlashAttribute("errorCategory", "TRANSIENT");
		} catch (IllegalStateException e) {
			redirectAttributes.addFlashAttribute("errorMessage", "Calendar: " + e.getMessage());
		}
		return "redirect:/admin/races/" + id;
	}

	@PostMapping("/{id}/generate-lineup")
	public String generateLineup(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateLineup(id), "Lineup graphic generated", redirectAttributes);
	}

	@PostMapping("/{id}/generate-results")
	public String generateResults(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateResults(id), "Results graphic generated", redirectAttributes);
	}

	@PostMapping("/{id}/generate-provisional")
	public String generateProvisional(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateProvisional(id), "Provisional scores graphic generated", redirectAttributes);
	}

	@PostMapping("/{id}/generate-settings")
	public String generateSettings(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateSettings(id), "Settings graphic generated", redirectAttributes);
	}

	@PostMapping("/{id}/generate-lobby-settings")
	public String generateLobbySettings(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateLobbySettings(id), "Lobby settings graphic generated", redirectAttributes);
	}

	@PostMapping("/{id}/generate-overlay")
	public String generateOverlay(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		return generateGraphic(id, () -> raceGraphicService.generateOverlay(id), "Overlay graphic generated", redirectAttributes);
	}

	private String generateGraphic(UUID id, Runnable generation, String successMessage, RedirectAttributes redirectAttributes) {
		try {
			generation.run();
			redirectAttributes.addFlashAttribute("successMessage", successMessage);
		} catch (RuntimeException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/races/" + id;
	}

	@GetMapping("/attachments/{attachmentId}/download")
	public ResponseEntity<Resource> downloadAttachment(@PathVariable UUID attachmentId) {
		return raceAttachmentService.downloadAttachment(attachmentId);
	}

	@PostMapping("/{id}/delete")
	public String delete(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		UUID matchdayId = raceService.deleteRace(id);
		redirectAttributes.addFlashAttribute("successMessage", "Race deleted");
		return "redirect:/admin/races?matchdayId=" + matchdayId;
	}

	@GetMapping("/team-choices")
	@ResponseBody
	public List<MatchGroupService.TeamChoice> teamChoices(@RequestParam UUID matchdayId) {
		return raceFormDataService.getTeamChoices(matchdayId);
	}

	@GetMapping("/used-selections")
	@ResponseBody
	public Map<String, Object> usedSelections(
			@RequestParam UUID seasonId,
			@RequestParam(required = false) UUID homeTeamId,
			@RequestParam(required = false) UUID excludeRaceId) {
		return raceFormDataService.getUsedSelections(seasonId, homeTeamId, excludeRaceId);
	}

	private RaceForm toRaceForm(RaceService.RaceData data) {
		var form = new RaceForm();
		form.setId(data.id());
		form.setMatchdayId(data.matchdayId());
		form.setHomeTeamId(data.homeTeamId());
		form.setLoadedHomeTeamId(data.homeTeamId());
		form.setAwayTeamId(data.awayTeamId());
		form.setTrackId(data.trackId());
		form.setCarId(data.carId());
        form.setCarPoolEntryId(data.carPoolEntryId());
		form.startInstant(data.dateTime());
		form.setNumberOfLaps(data.numberOfLaps());
		form.setTyreWearMultiplier(data.tyreWearMultiplier());
		form.setFuelConsumptionMultiplier(data.fuelConsumptionMultiplier());
		form.setRefuelingSpeed(data.refuelingSpeed());
		form.setInitialFuel(data.initialFuel());
		form.setNumberOfRequiredPitStops(data.numberOfRequiredPitStops());
		form.setTimeProgressionMode(data.timeProgressionMode());
		form.setTimeProgressionMultiplier(data.timeProgressionMultiplier());
		form.setWeather(data.weather());
		form.setTimeOfDay(data.timeOfDay());
		form.setAvailableTyres(data.availableTyres());
		form.setMandatoryTyres(data.mandatoryTyres());
        form.setLobbyRulesProfile(data.lobbyRulesProfile());
        form.setStartType(data.startType());
        form.setSlipstream(data.slipstream());
		for (var rd : data.results()) {
			var rf = new RaceResultForm();
			rf.setDriverId(rd.driverId());
			rf.setDriverPsnId(rd.driverPsnId());
			rf.setTeamShortName(rd.teamShortName());
			rf.setPosition(rd.position());
			rf.setQualiPosition(rd.qualiPosition());
			rf.setFastestLap(rd.fastestLap());
			rf.setOutcome(rd.outcome());
			rf.setRacePoints(rd.outcome() == null || rd.racePoints());
			form.getResults().add(rf);
		}
		return form;
	}
}
