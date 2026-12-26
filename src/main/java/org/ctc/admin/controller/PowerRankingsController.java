package org.ctc.admin.controller;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.SocialGraphicService;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.admin.service.SocialShareService;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.PowerRankingService.Sheet;
import org.ctc.domain.service.SeasonManagementService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/tools/power-rankings")
@RequiredArgsConstructor
public class PowerRankingsController {

    private final PowerRankingService powerRankings;
    private final BroadcastGraphicService broadcastGraphics;
    private final SeasonManagementService seasonManagementService;
    private final SocialShareService socialShares;
    private final SocialGraphicService socialGraphics;

    /** Links from before the stands name the season by {@code year} and {@code number}. */
    @GetMapping
    public String index(@RequestParam(required = false) UUID seasonId,
                        @RequestParam(required = false) UUID stand,
                        @RequestParam(required = false) Integer year,
                        @RequestParam(required = false) Integer number,
                        Model model) {
        var seasons = seasonManagementService.findAll();
        model.addAttribute("seasons", seasons);
        seasons.stream().filter(season -> selected(season, seasonId, year, number)).findFirst()
                .ifPresent(season -> model.addAttribute("ranking", powerRankings.view(season.getId(), stand)));
        return "admin/power-rankings";
    }

    private static boolean selected(Season season, UUID seasonId, Integer year, Integer number) {
        if (seasonId != null) return season.getId().equals(seasonId);
        if (year != null && number != null) return season.getYear() == year && season.getNumber() == number;
        return season.isActive();
    }

    @PostMapping("/save")
    public String save(@RequestParam UUID seasonId, @RequestParam UUID stand,
                       @RequestParam(defaultValue = "") String subtitle,
                       @RequestParam("teamIds") List<UUID> teamIds, RedirectAttributes redirectAttributes) {
        try {
            store(seasonId, stand, subtitle, teamIds);
            redirectAttributes.addFlashAttribute("successMessage", "Power rankings saved");
        } catch (ValidationException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/tools/power-rankings?seasonId=" + seasonId + "&stand=" + stand;
    }

    @PostMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam UUID seasonId, @RequestParam UUID stand,
                                           @RequestParam(defaultValue = "") String subtitle,
                                           @RequestParam("teamIds") List<UUID> teamIds) {
        var sheet = store(seasonId, stand, subtitle, teamIds);
        try {
            byte[] png = broadcastGraphics.powerRankings(sheet);
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_PNG)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"Power Rankings.png\"")
                    .body(png);
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate power rankings graphic", e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/social")
    public String social(@RequestParam UUID seasonId, @RequestParam UUID stand,
                         @RequestParam(defaultValue = "") String subtitle,
                         @RequestParam("teamIds") List<UUID> teamIds,
                         Model model) {
        var sheet = store(seasonId, stand, subtitle, teamIds);
        model.addAttribute("socialRankings", socialShares.powerRankings(sheet));
        model.addAttribute("seasonId", seasonId);
        model.addAttribute("stand", stand);
        model.addAttribute("subtitle", sheet.subtitle());
        model.addAttribute("teamIds", sheet.teams().stream().map(team -> team.getTeam().getId()).toList());
        return "admin/power-rankings-social";
    }

    @GetMapping("/social/preview.png")
    public ResponseEntity<byte[]> previewSocial(@RequestParam(required = false) UUID seasonId,
                                                @RequestParam(required = false) UUID stand,
                                                @RequestParam(defaultValue = "") String subtitle,
                                                @RequestParam(name = "teamIds", required = false) List<UUID> teamIds,
                                                @RequestParam(defaultValue = "") String format) {
        return social(seasonId, stand, subtitle, teamIds, format, true);
    }

    @PostMapping("/social/download")
    public ResponseEntity<byte[]> downloadSocial(@RequestParam(required = false) UUID seasonId,
                                                 @RequestParam(required = false) UUID stand,
                                                 @RequestParam(defaultValue = "") String subtitle,
                                                 @RequestParam(name = "teamIds", required = false) List<UUID> teamIds,
                                                 @RequestParam(defaultValue = "") String format) {
        return social(seasonId, stand, subtitle, teamIds, format, false);
    }

    private Sheet store(UUID seasonId, UUID stand, String subtitle, List<UUID> teamIds) {
        var saved = powerRankings.save(seasonId, stand, subtitle, teamIds);
        if (saved.changed()) broadcastGraphics.dropPowerRankings(stand);
        return saved.sheet();
    }

    private ResponseEntity<byte[]> social(UUID seasonId, UUID stand, String subtitle, List<UUID> teamIds,
                                          String formatName, boolean preview) {
        var format = SocialFormat.parse(formatName);
        if (format.isEmpty() || seasonId == null || stand == null || teamIds == null || teamIds.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        var sheet = powerRankings.preview(seasonId, stand, subtitle, teamIds);
        try {
            var files = socialGraphics.powerRankings(sheet, format.get(), preview);
            var season = sheet.season();
            return preview ? SocialResponses.preview(files)
                    : SocialResponses.download(files, "power rankings " + season.getYear() + " " + season.getNumber()
                            + " " + sheet.subtitle() + format.get().fileSuffix());
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate power rankings social graphic", e);
            return ResponseEntity.internalServerError().build();
        }
    }
}
