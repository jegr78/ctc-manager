package org.ctc.admin.controller;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.PowerRankingsGraphicService;
import org.ctc.admin.service.SocialGraphicService;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.admin.service.SocialShareService;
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

@Slf4j
@Controller
@RequestMapping("/admin/tools/power-rankings")
@RequiredArgsConstructor
public class PowerRankingsController {

    private final PowerRankingsGraphicService powerRankingsGraphicService;
    private final BroadcastGraphicService broadcastGraphics;
    private final SeasonManagementService seasonManagementService;
    private final SocialShareService socialShares;
    private final SocialGraphicService socialGraphics;

    @GetMapping
    public String index(@RequestParam(required = false) Integer year,
                        @RequestParam(required = false) Integer number,
                        Model model) {
        model.addAttribute("seasonGroups", seasonManagementService.getSeasonGroupOptions());
        model.addAttribute("selectedYear", year);
        model.addAttribute("selectedNumber", number);

        if (year != null && number != null) {
            var teams = powerRankingsGraphicService.loadTeamsForSeasonGroup(year, number);
            model.addAttribute("teams", teams);
        }

        return "admin/power-rankings";
    }

    @PostMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam int year,
                                           @RequestParam int number,
                                           @RequestParam(defaultValue = "") String subtitle,
                                           @RequestParam("teamIds") List<UUID> teamIds) {
        try {
            byte[] png = broadcastGraphics.powerRankings(year, number, subtitle, teamIds);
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
    public String social(@RequestParam Integer year,
                         @RequestParam Integer number,
                         @RequestParam(defaultValue = "") String subtitle,
                         @RequestParam("teamIds") List<UUID> teamIds,
                         Model model) {
        model.addAttribute("socialRankings", socialShares.powerRankings(year, number, subtitle, teamIds));
        model.addAttribute("year", year);
        model.addAttribute("number", number);
        model.addAttribute("subtitle", subtitle);
        model.addAttribute("teamIds", teamIds);
        return "admin/power-rankings-social";
    }

    @GetMapping("/social/preview.png")
    public ResponseEntity<byte[]> previewSocial(@RequestParam(required = false) Integer year,
                                                @RequestParam(required = false) Integer number,
                                                @RequestParam(defaultValue = "") String subtitle,
                                                @RequestParam(name = "teamIds", required = false) List<UUID> teamIds,
                                                @RequestParam(defaultValue = "") String format) {
        return social(year, number, subtitle, teamIds, format, true);
    }

    @PostMapping("/social/download")
    public ResponseEntity<byte[]> downloadSocial(@RequestParam(required = false) Integer year,
                                                 @RequestParam(required = false) Integer number,
                                                 @RequestParam(defaultValue = "") String subtitle,
                                                 @RequestParam(name = "teamIds", required = false) List<UUID> teamIds,
                                                 @RequestParam(defaultValue = "") String format) {
        return social(year, number, subtitle, teamIds, format, false);
    }

    private ResponseEntity<byte[]> social(Integer year, Integer number, String subtitle, List<UUID> teamIds,
                                          String formatName, boolean preview) {
        var format = SocialFormat.parse(formatName);
        if (format.isEmpty() || year == null || number == null || teamIds == null || teamIds.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        try {
            var files = socialGraphics.powerRankings(year, number, subtitle, teamIds, format.get(), preview);
            return preview ? SocialResponses.preview(files)
                    : SocialResponses.download(files, "power rankings " + year + " " + number + format.get().fileSuffix());
        } catch (IOException | RuntimeException e) {
            log.error("Failed to generate power rankings social graphic", e);
            return ResponseEntity.internalServerError().build();
        }
    }
}
