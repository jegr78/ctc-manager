package org.ctc.dataimport;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.SeasonManagementService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/import/lobby-settings")
@RequiredArgsConstructor
public class LobbySettingsImportController {

    private final LobbySettingsImportService imports;
    private final GoogleSheetsService sheets;
    private final SeasonManagementService seasons;

    @GetMapping
    public String form(@RequestParam(required = false) UUID seasonId, Model model) {
        return form(seasonId, (String) model.getAttribute("links"), model);
    }

    @PostMapping("/preview")
    public String preview(@RequestParam UUID seasonId, @RequestParam String links, Model model) {
        try {
            model.addAttribute("preview", imports.preview(seasonId, links));
            model.addAttribute("links", links);
            model.addAttribute("season", seasons.findById(seasonId));
            return "admin/lobby-settings-import-preview";
        } catch (BusinessRuleException rejected) {
            model.addAttribute("errorMessage", rejected.getMessage());
            return form(seasonId, links, model);
        }
    }

    @PostMapping("/save")
    public String save(@ModelAttribute LobbySettingsImportForm form, RedirectAttributes redirect) {
        try {
            redirect.addFlashAttribute("outcomes", imports.save(form.getSeasonId(), form.selections()));
        } catch (BusinessRuleException rejected) {
            redirect.addFlashAttribute("errorMessage", rejected.getMessage());
            redirect.addFlashAttribute("links", form.getLinks());
        }
        return "redirect:/admin/import/lobby-settings?seasonId=" + form.getSeasonId();
    }

    private String form(UUID seasonId, String links, Model model) {
        model.addAttribute("seasons", seasons.findAll());
        model.addAttribute("seasonId", seasonId);
        model.addAttribute("links", links);
        model.addAttribute("maxSheets", LobbySettingsImportService.MAX_SHEETS);
        model.addAttribute("sheetsAvailable", sheets.isAvailable());
        return "admin/lobby-settings-import";
    }
}
