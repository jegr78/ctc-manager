package org.ctc.admin.controller;

import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.SocialGraphicService;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.admin.service.SocialShareService;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.service.StandingsViewService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Slf4j
@Controller
@RequestMapping("/admin/standings")
@RequiredArgsConstructor
public class StandingsController {

	private final StandingsViewService standingsViewService;
	private final SocialShareService socialShares;
	private final SocialGraphicService socialGraphics;

	@GetMapping
	public String standings(@RequestParam(required = false) UUID phase,
	                        @RequestParam(required = false) UUID group,
	                        @RequestParam(required = false) String seasonId,
	                        @RequestParam(required = false) UUID matchday,
	                        Model model) {
		var view = standingsViewService.buildView(phase, group, seasonId, matchday);

		model.addAttribute("seasons", view.seasons());
		model.addAttribute("isAlltime", view.isAlltime());
		model.addAttribute("matchdays", view.matchdays());
		model.addAttribute("groupTabMatchdayId", view.groupTabMatchdayId());
		model.addAttribute("hasRegularPhase", view.hasRegularPhase());

		if (view.selectedSeason() != null) {
			model.addAttribute("selectedSeason", view.selectedSeason());
		}
		if (view.selectedSeasonId() != null) {
			model.addAttribute("selectedSeasonId", view.selectedSeasonId());
		}
		if (!view.allPhases().isEmpty()) {
			model.addAttribute("allPhases", view.allPhases());
		}
		if (view.standings() != null) {
			model.addAttribute("standings", view.standings());
		}
		if (view.driverRanking() != null) {
			model.addAttribute("driverRanking", view.driverRanking());
		}

		if (view.isAlltime() || view.phase() != null || (view.selectedSeason() != null && !view.hasRegularPhase())) {
			model.addAttribute("phase", view.phase());
			model.addAttribute("groups", view.groups());
			model.addAttribute("combinedView", view.combinedView());
			model.addAttribute("showGroupColumn", view.showGroupColumn());
			model.addAttribute("showBuchholz", view.showBuchholz());
		}
		if (view.phase() != null) {
			model.addAttribute("selectedGroupId", view.selectedGroupId());
		}

		model.addAttribute("socialStandings", socialShares.standings(view.selectedGroupId() == null && !view.matchdays().isPast() ? view.phase() : null, view.standings()));
		return "admin/standings";
	}

	@GetMapping("/{phaseId}/social/standings.png")
	public ResponseEntity<byte[]> previewSocial(@PathVariable UUID phaseId, @RequestParam String format) throws GraphicRenderException {
		return social(phaseId, format, true);
	}

	@PostMapping("/{phaseId}/download-social")
	public ResponseEntity<byte[]> downloadSocial(@PathVariable UUID phaseId, @RequestParam String format) throws GraphicRenderException {
		return social(phaseId, format, false);
	}

	private ResponseEntity<byte[]> social(UUID phaseId, String formatName, boolean preview) throws GraphicRenderException {
		var format = SocialFormat.parse(formatName);
		if (format.isEmpty()) return ResponseEntity.badRequest().build();
		try {
			var rendered = socialGraphics.standings(phaseId, format.get(), preview);
			return preview ? SocialResponses.preview(rendered.files()) : SocialResponses.download(rendered.files(), rendered.name());
		} catch (GraphicRenderException e) {
			throw e;
		} catch (IOException | RuntimeException e) {
			log.error("Failed to generate standings graphic for phase {}", phaseId, e);
			return ResponseEntity.internalServerError().build();
		}
	}
}
