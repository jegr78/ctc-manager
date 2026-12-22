package org.ctc.admin.controller;

import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.CreateMatchdayRequest;
import org.ctc.admin.dto.MatchdayForm;
import org.ctc.admin.dto.MatchdayPairingsForm;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.DiscordMatchdayViewService;
import org.ctc.admin.service.MatchdayOverviewGraphicService;
import org.ctc.admin.service.SocialGraphicService;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.admin.service.SocialShareService;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.service.DiscordPostService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.service.MatchService;
import org.ctc.domain.service.MatchdayService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/matchdays")
@RequiredArgsConstructor
public class MatchdayController {

    private final MatchdayService matchdayService;
    private final org.ctc.trailer.TrailerViewService trailerViews;
    private final org.ctc.admin.service.PickWindowAdminService pickWindows;
    private final MatchdayOverviewGraphicService overviewGraphicService;
    private final BroadcastGraphicService broadcastGraphics;
    private final MatchService matchService;
    private final DiscordPostService discordPostService;
    private final DiscordMatchdayViewService discordMatchdayViewService;
    private final SocialShareService socialShares;
    private final SocialGraphicService socialGraphics;

    @GetMapping
    public String list(@RequestParam(required = false) UUID seasonId, Model model) {
        var data = matchdayService.getMatchdayList(seasonId);
        model.addAttribute("matchdays", data.matchdays());
        if (data.selectedSeasonId() != null) {
            model.addAttribute("selectedSeasonId", data.selectedSeasonId());
        }
        model.addAttribute("seasons", data.seasons());
        return "admin/matchdays";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable UUID id, Model model) {
        var data = matchdayService.getMatchdayDetail(id);
        var matchday = data.matchday();
        model.addAttribute("matchday", matchday);
        model.addAttribute("lineupsByTeam", data.lineupsByTeam());
        model.addAttribute("raceCarPresentations", data.carPresentations());
        model.addAttribute("hasMatches", data.hasMatches());
        model.addAttribute("hasSchedule", data.hasSchedule());
        model.addAttribute("scheduleMissingCount", data.scheduleMissingCount());
        model.addAttribute("hasResults", data.hasResults());
        model.addAttribute("pageTitle", "Matchday: " + matchday.getLabel());
        model.addAllAttributes(discordMatchdayViewService.buildMatchdayDiscordModel(matchday));
        model.addAttribute("trailer", trailerViews.view(new org.ctc.trailer.TrailerScope.MatchdayScope(id)));
        model.addAttribute("socialAnnouncement", socialShares.matchdayAnnouncement(matchday));
        model.addAttribute("socialResults", socialShares.matchdayResults(matchday));
        return "admin/matchday-detail";
    }

    @PostMapping("/{id}/post-matchday-results")
    public String postMatchdayResults(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            Matchday matchday = matchdayService.getMatchdayDetail(id).matchday();
            discordPostService.postMatchdayResults(matchday);
            redirectAttributes.addFlashAttribute("successMessage", "Match day results posted.");
        } catch (BusinessRuleException e) {
            applyErrorFlash(redirectAttributes, e, "Post match day results");
        } catch (DiscordApiException e) {
            applyErrorFlash(redirectAttributes, e, "Post match day results");
        }
        return "redirect:/admin/matchdays/" + id;
    }

    @PostMapping("/{id}/post-power-rankings")
    public String postPowerRankings(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            Matchday matchday = matchdayService.getMatchdayDetail(id).matchday();
            discordPostService.postPowerRankings(matchday);
            redirectAttributes.addFlashAttribute("successMessage", "Power rankings posted.");
        } catch (BusinessRuleException e) {
            applyErrorFlash(redirectAttributes, e, "Post power rankings");
        } catch (DiscordApiException e) {
            applyErrorFlash(redirectAttributes, e, "Post power rankings");
        }
        return "redirect:/admin/matchdays/" + id;
    }

    @GetMapping("/{id}/edit-pairings")
    public String editPairings(@PathVariable UUID id, Model model) {
        var form = pickWindows.matchdayForm(id);
        var matchday = matchdayService.getMatchdayDetail(id).matchday();
        model.addAttribute("form", form);
        model.addAttribute("matchday", matchday);
        return "admin/matchday-pairings-form";
    }

    @PostMapping("/{id}/save-pairings")
    public String savePairings(@PathVariable UUID id,
                                @Valid @ModelAttribute("form") MatchdayPairingsForm form,
                                BindingResult result,
                                java.security.Principal principal,
                                RedirectAttributes redirectAttributes,
                                Model model) {
        if (result.hasErrors()) {
            model.addAttribute("matchday", matchdayService.getMatchdayDetail(id).matchday());
            return "admin/matchday-pairings-form";
        }
        try {
            pickWindows.saveMatchday(id, form, principal);
        } catch (BusinessRuleException rejected) {
            result.reject("pickWindow", rejected.getMessage());
            model.addAttribute("matchday", matchdayService.getMatchdayDetail(id).matchday());
            return "admin/matchday-pairings-form";
        }
        redirectAttributes.addFlashAttribute("successMessage", "Matchday picks settings saved.");
        return "redirect:/admin/matchdays/" + id;
    }

    @PostMapping("/{id}/post-matchday-pairings")
    public String postMatchdayPairings(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            Matchday matchday = matchdayService.getMatchdayDetail(id).matchday();
            discordPostService.postMatchdayPairings(matchday);
            redirectAttributes.addFlashAttribute("successMessage", "Matchday Pairings posted.");
        } catch (BusinessRuleException e) {
            applyErrorFlash(redirectAttributes, e, "Post Matchday Pairings");
        } catch (DiscordApiException e) {
            applyErrorFlash(redirectAttributes, e, "Post Matchday Pairings");
        }
        return "redirect:/admin/matchdays/" + id;
    }

    @PostMapping("/{id}/post-matchday-schedule")
    public String postMatchdaySchedule(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            Matchday matchday = matchdayService.getMatchdayDetail(id).matchday();
            discordPostService.postMatchdaySchedule(matchday);
            redirectAttributes.addFlashAttribute("successMessage", "Matchday Schedule posted.");
        } catch (BusinessRuleException e) {
            applyErrorFlash(redirectAttributes, e, "Post Matchday Schedule");
        } catch (DiscordApiException e) {
            applyErrorFlash(redirectAttributes, e, "Post Matchday Schedule");
        }
        return "redirect:/admin/matchdays/" + id;
    }

    private void applyErrorFlash(RedirectAttributes ra, DiscordApiException e, String action) {
        String message = switch (e.category()) {
            case TRANSIENT -> DiscordApiExceptionMapper.transientMessage(e);
			case DISABLED -> DiscordApiExceptionMapper.DISABLED_MESSAGE;
            case AUTH -> DiscordApiExceptionMapper.AUTH_MESSAGE;
            case MISSING_PERMISSIONS -> DiscordApiExceptionMapper.MISSING_PERMISSIONS_MESSAGE;
            case NOT_FOUND -> DiscordApiExceptionMapper.NOT_FOUND_MESSAGE;
            case CATEGORY_FULL -> DiscordApiExceptionMapper.CATEGORY_FULL_MESSAGE;
        };
        String category = e.category().name().toLowerCase().replace('_', '-');
        log.warn("{} failed: category={}, exception={}", action, category, e.getClass().getSimpleName());
        ra.addFlashAttribute("errorMessage", message);
        ra.addFlashAttribute("errorCategory", category);
    }

    private void applyErrorFlash(RedirectAttributes ra, BusinessRuleException e, String action) {
        log.warn("{} failed: category=data-incomplete, message={}", action, e.getMessage());
        ra.addFlashAttribute("errorMessage", e.getMessage());
        ra.addFlashAttribute("errorCategory", "data-incomplete");
    }

    @GetMapping("/new")
    public String create(@RequestParam(required = false) UUID seasonId, Model model) {
        model.addAttribute("pageTitle", "New Matchday");
        var form = new MatchdayForm();
        if (seasonId != null) {
            form.setSeasonId(seasonId);
            model.addAttribute("season", matchdayService.findSeasonById(seasonId));
        }
        model.addAttribute("form", form);
        model.addAttribute("seasons", matchdayService.getAllSeasons());
        return "admin/matchday-form";
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        var matchday = matchdayService.getMatchdayDetail(id).matchday();
        model.addAttribute("pageTitle", "Edit Matchday");
        var form = new MatchdayForm();
        form.setId(matchday.getId());
        form.setLabel(matchday.getLabel());
        form.setSortIndex(matchday.getSortIndex());
        form.setSeasonId(matchday.getSeason().getId());
        model.addAttribute("form", form);
        model.addAttribute("season", matchday.getSeason());
        model.addAttribute("seasons", matchdayService.getAllSeasons());
        return "admin/matchday-form";
    }

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute("form") MatchdayForm form,
                       BindingResult result,
                       RedirectAttributes redirectAttributes,
                       Model model) {
        if (result.hasErrors()) {
            model.addAttribute("pageTitle", form.getId() != null ? "Edit Matchday" : "New Matchday");
            model.addAttribute("seasons", matchdayService.getAllSeasons());
            if (form.getSeasonId() != null) {
                model.addAttribute("season", matchdayService.findSeasonById(form.getSeasonId()));
            }
            return "admin/matchday-form";
        }
        var saved = matchdayService.saveMatchday(
                form.getLabel(), form.getSortIndex(), form.getSeasonId(), form.getId());
        redirectAttributes.addFlashAttribute("successMessage", "Matchday saved: " + saved.getLabel());
        String redirectUrl = "/admin/matchdays";
        if (form.getSeasonId() != null) {
            redirectUrl += "?seasonId=" + form.getSeasonId();
        }
        return "redirect:" + redirectUrl;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        var seasonId = matchdayService.deleteMatchday(id);
        redirectAttributes.addFlashAttribute("successMessage", "Matchday deleted");
        return "redirect:/admin/matchdays?seasonId=" + seasonId;
    }

    @PostMapping("/{id}/download-overview")
    public ResponseEntity<byte[]> downloadOverview(@PathVariable UUID id) {
        try {
            var matchday = matchdayService.getMatchdayDetail(id).matchday();
            byte[] png = overviewGraphicService.generateOverview(matchday);
            return buildPngResponse(png, matchday.getLabel(), "overview");
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate overview graphic for matchday {}", id, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/{id}/social/pairings.png")
    public ResponseEntity<byte[]> previewPairings(@PathVariable UUID id, @RequestParam String format) {
        return socialPng(format, true, "pairings", id, (matchday, f) -> socialGraphics.matchdayPairings(matchday, f, true));
    }

    @PostMapping("/{id}/download-pairings")
    public ResponseEntity<byte[]> downloadPairings(@PathVariable UUID id, @RequestParam String format) {
        return socialPng(format, false, "pairings", id, (matchday, f) -> socialGraphics.matchdayPairings(matchday, f, false));
    }

    @GetMapping("/{id}/social/results.png")
    public ResponseEntity<byte[]> previewResults(@PathVariable UUID id, @RequestParam String format) {
        return socialPng(format, true, "results", id, socialGraphics::matchdayResults);
    }

    @GetMapping("/{matchdayId}/matches/{matchId}/social/match-results.png")
    public ResponseEntity<byte[]> previewMatchResults(@PathVariable UUID matchdayId, @PathVariable UUID matchId,
                                                      @RequestParam String format) {
        return socialMatchPng(format, true, matchId);
    }

    private interface MatchdayRender {
        byte[] render(Matchday matchday, SocialFormat format) throws IOException;
    }

    private ResponseEntity<byte[]> socialPng(String formatName, boolean preview, String type, UUID id, MatchdayRender render) {
        var format = SocialFormat.parse(formatName);
        if (format.isEmpty()) return ResponseEntity.badRequest().build();
        try {
            var matchday = matchdayService.getMatchdayDetail(id).matchday();
            return pngResponse(render.render(matchday, format.get()), preview, matchday.getLabel(), type + format.get().fileSuffix());
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate {} graphic for matchday {}", type, id, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    private ResponseEntity<byte[]> socialMatchPng(String formatName, boolean preview, UUID matchId) {
        var format = SocialFormat.parse(formatName);
        if (format.isEmpty()) return ResponseEntity.badRequest().build();
        try {
            var match = matchService.getMatch(matchId);
            byte[] png = socialGraphics.matchResults(match, format.get());
            String label = match.getHomeTeam().getShortName() + "-vs-" + match.getAwayTeam().getShortName();
            return pngResponse(png, preview, label, "match-results" + format.get().fileSuffix());
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate match results graphic for match {}", matchId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    private ResponseEntity<byte[]> pngResponse(byte[] png, boolean preview, String label, String type) {
        if (preview) {
            return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).header(HttpHeaders.CACHE_CONTROL, "no-store").body(png);
        }
        return buildPngResponse(png, label, type);
    }

    @PostMapping("/{id}/download-schedule")
    public ResponseEntity<byte[]> downloadSchedule(@PathVariable UUID id) {
        try {
            var matchday = matchdayService.getMatchdayDetail(id).matchday();
            byte[] png = broadcastGraphics.matchdaySchedule(matchday);
            return buildPngResponse(png, matchday.getLabel(), "schedule");
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate schedule graphic for matchday {}", id, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/{id}/download-results")
    public ResponseEntity<byte[]> downloadResults(@PathVariable UUID id,
                                                  @RequestParam(defaultValue = "landscape") String format) {
        return socialPng(format, false, "results", id, socialGraphics::matchdayResults);
    }

    @PostMapping("/{matchdayId}/matches/{matchId}/download-match-results")
    public ResponseEntity<byte[]> downloadMatchResults(@PathVariable UUID matchdayId, @PathVariable UUID matchId,
                                                       @RequestParam(defaultValue = "landscape") String format) {
        return socialMatchPng(format, false, matchId);
    }

    private ResponseEntity<byte[]> buildPngResponse(byte[] png, String matchdayLabel, String type) {
        String filename = matchdayLabel.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + type + ".png";
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .body(png);
    }

    @GetMapping("/by-season")
    @ResponseBody
    public List<MatchdayService.MatchdayData> matchdaysBySeason(@RequestParam UUID seasonId) {
        return matchdayService.getMatchdaysBySeason(seasonId);
    }

    @PostMapping("/create-inline")
    @ResponseBody
    public ResponseEntity<MatchdayService.MatchdayData> createInline(@Valid @RequestBody CreateMatchdayRequest request) {
        var dto = matchdayService.createInline(request.seasonId(), request.label());
        return ResponseEntity.status(HttpStatus.CREATED).body(dto);
    }
}
