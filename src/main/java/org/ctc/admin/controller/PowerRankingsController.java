package org.ctc.admin.controller;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.SocialGraphicService;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.admin.service.SocialShareService;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.PowerRankingService.Sheet;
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
    private final SocialShareService socialShares;
    private final SocialGraphicService socialGraphics;

    /** Links from before the stands name the season by {@code year} and {@code number}. */
    @GetMapping
    public String index(@RequestParam(required = false) UUID seasonId,
                        @RequestParam(required = false) UUID stand,
                        @RequestParam(required = false) Integer year,
                        @RequestParam(required = false) Integer number,
                        Model model) {
        model.addAttribute("seasons", powerRankings.seasons());
        powerRankings.open(seasonId, stand, year, number).ifPresent(view -> model.addAttribute("ranking", view));
        return "admin/power-rankings";
    }

    @PostMapping("/save")
    public String save(@RequestParam UUID seasonId, @RequestParam UUID stand,
                       @RequestParam(defaultValue = "") String subtitle,
                       @RequestParam("teamIds") List<UUID> teamIds,
                       @RequestParam(defaultValue = "") List<String> ratings, RedirectAttributes redirectAttributes) {
        try {
            store(seasonId, stand, subtitle, teamIds, ratings);
            redirectAttributes.addFlashAttribute("successMessage", "Power rankings saved");
        } catch (ValidationException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/tools/power-rankings?seasonId=" + seasonId + "&stand=" + stand;
    }

    @PostMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam UUID seasonId, @RequestParam UUID stand,
                                           @RequestParam(defaultValue = "") String subtitle,
                                           @RequestParam("teamIds") List<UUID> teamIds,
                                           @RequestParam(defaultValue = "") List<String> ratings) throws GraphicRenderException {
        var sheet = store(seasonId, stand, subtitle, teamIds, ratings);
        try {
            byte[] png = broadcastGraphics.powerRankings(sheet);
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_PNG)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"Power Rankings.png\"")
                    .body(png);
        } catch (GraphicRenderException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate power rankings graphic", e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/social")
    public String social(@RequestParam UUID seasonId, @RequestParam UUID stand,
                         @RequestParam(defaultValue = "") String subtitle,
                         @RequestParam("teamIds") List<UUID> teamIds,
                         @RequestParam(defaultValue = "") List<String> ratings,
                         Model model) {
        var sheet = store(seasonId, stand, subtitle, teamIds, ratings);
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
                                                @RequestParam(defaultValue = "") String format) throws GraphicRenderException {
        return social(seasonId, stand, subtitle, teamIds, format, true);
    }

    @PostMapping("/social/download")
    public ResponseEntity<byte[]> downloadSocial(@RequestParam(required = false) UUID seasonId,
                                                 @RequestParam(required = false) UUID stand,
                                                 @RequestParam(defaultValue = "") String subtitle,
                                                 @RequestParam(name = "teamIds", required = false) List<UUID> teamIds,
                                                 @RequestParam(defaultValue = "") String format) throws GraphicRenderException {
        return social(seasonId, stand, subtitle, teamIds, format, false);
    }

    /** Ratings come in the order of the teams; without one per team the stored ones stay. */
    private static Map<UUID, Integer> ratings(List<UUID> teamIds, List<String> values) {
        var ratings = new HashMap<UUID, Integer>();
        if (values.size() != teamIds.size()) return ratings;
        for (int i = 0; i < values.size(); i++) {
            try {
                ratings.put(teamIds.get(i), values.get(i).isBlank() ? null : Integer.valueOf(values.get(i).strip()));
            } catch (NumberFormatException e) {
                throw new ValidationException("A rating must be a whole number");
            }
        }
        return ratings;
    }

    private Sheet store(UUID seasonId, UUID stand, String subtitle, List<UUID> teamIds, List<String> ratings) {
        var saved = powerRankings.save(seasonId, stand, subtitle, teamIds, ratings(teamIds, ratings));
        broadcastGraphics.dropPowerRankings(saved.outdated());
        return saved.sheet();
    }

    private ResponseEntity<byte[]> social(UUID seasonId, UUID stand, String subtitle, List<UUID> teamIds,
                                          String formatName, boolean preview) throws GraphicRenderException {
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
        } catch (GraphicRenderException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate power rankings social graphic", e);
            return ResponseEntity.internalServerError().build();
        }
    }
}
