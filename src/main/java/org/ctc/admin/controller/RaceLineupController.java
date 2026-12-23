package org.ctc.admin.controller;

import static org.springframework.util.StringUtils.hasText;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.RaceLineupService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/races")
@RequiredArgsConstructor
public class RaceLineupController {

	private final RaceLineupService raceLineupService;
	private final DriverService driverService;

	@GetMapping("/{raceId}/lineup")
	public String lineup(@PathVariable UUID raceId, Model model) {
		var data = raceLineupService.getLineupData(raceId);
		var teamEntries = new ArrayList<RaceLineupService.LineupTeamEntry>();
		if (data.homeEntry() != null) {
			teamEntries.add(data.homeEntry());
		}
		if (data.awayEntry() != null) {
			teamEntries.add(data.awayEntry());
		}

		model.addAttribute("pageTitle", "Race Lineup");
		model.addAttribute("race", data.race());
		model.addAttribute("teamEntries", teamEntries);
		model.addAttribute("foreignRows", data.foreignRows());
		model.addAttribute("registeredTeams", data.registeredTeams());
		model.addAttribute("driverAssignments", raceLineupService.getDriverAssignments(raceId));
		model.addAttribute("guestLineups", raceLineupService.getGuestLineups(raceId));
		var allDrivers = driverService.findAllWithAliases();
		var storedPsnIds = raceLineupService.getStoredPsnIds(raceId);
		model.addAttribute("allDrivers", allDrivers);
		model.addAttribute("storedPsnIds", storedPsnIds);
		model.addAttribute("alternativePsnIds", raceLineupService.getAlternativePsnIds(allDrivers, storedPsnIds));
		return "admin/race-lineup";
	}

	@PostMapping("/{raceId}/lineup")
	public String saveLineup(@PathVariable UUID raceId,
	                         @RequestParam MultiValueMap<String, String> params,
	                         RedirectAttributes redirectAttributes) {
		var rosterAssignments = new HashMap<UUID, UUID>();
		var guestAssignments = new HashMap<UUID, UUID>();
		var psnIds = new HashMap<UUID, Set<String>>();
		int malformed = 0;
		int skippedGuests = 0;
		for (var entry : params.entrySet()) {
			var key = entry.getKey();
			boolean isRoster = key.startsWith("driver_");
			boolean isGuest = key.startsWith("guest_");
			if (key.startsWith("psn_")) {
				try {
					psnIds.put(UUID.fromString(key.substring("psn_".length())), new HashSet<>(entry.getValue()));
				} catch (IllegalArgumentException ex) {
					malformed++;
				}
				continue;
			}
			if (!isRoster && !isGuest) {
				continue;
			}
			var teams = entry.getValue().stream().filter(value -> hasText(value)).distinct().toList();
			if (teams.size() > 1) {
				redirectAttributes.addFlashAttribute("errorMessage", "Select each driver for one team only");
				return "redirect:/admin/races/" + raceId + "/lineup";
			}
			if (teams.isEmpty()) {
				if (isGuest) {
					skippedGuests++;
				}
				continue;
			}
			try {
				var prefix = isRoster ? "driver_" : "guest_";
				UUID driverId = UUID.fromString(key.substring(prefix.length()));
				UUID teamId = UUID.fromString(teams.getFirst());
				(isRoster ? rosterAssignments : guestAssignments).put(driverId, teamId);
			} catch (IllegalArgumentException ex) {
				malformed++;
			}
		}

		var saved = raceLineupService.saveLineup(raceId, rosterAssignments, guestAssignments, psnIds);
		redirectAttributes.addFlashAttribute("successMessage", "Lineup saved: " + saved.drivers() + " drivers assigned"
				+ (saved.graphicsOutdated() ? ". Existing graphics of this match still show the earlier PSN ID. Generate them again on the race page; delete the lineup graphic first." : ""));
		if (skippedGuests > 0) {
			redirectAttributes.addFlashAttribute("errorMessage",
					skippedGuests + " guest row(s) skipped — no team selected");
		} else if (malformed > 0) {
			redirectAttributes.addFlashAttribute("errorMessage",
					malformed + " entr(y/ies) skipped — invalid id");
		}
		return "redirect:/admin/races/" + raceId + "/lineup";
	}
}
