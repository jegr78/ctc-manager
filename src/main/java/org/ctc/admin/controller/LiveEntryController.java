package org.ctc.admin.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.LiveEntryForm;
import org.ctc.admin.service.LiveEntryAdminService;
import org.ctc.admin.service.LiveLinkAdminService;
import org.ctc.admin.service.LiveEntryAdminService.LivePage;
import org.ctc.domain.exception.ValidationException;
import org.ctc.live.LiveConflictException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@Controller
@RequestMapping("/admin/races/{raceId}/live")
@RequiredArgsConstructor
public class LiveEntryController {

    private final LiveEntryAdminService live;
    private final LiveLinkAdminService liveLinks;

    @InitBinder("liveForm")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("revision", "mode", "fastestLapDriverId", "rows[*].driverId", "rows[*].racePosition",
                "rows[*].qualiPosition");
    }

    @GetMapping
    public String view(@PathVariable UUID raceId, Model model) {
        var page = live.page(raceId);
        model.addAttribute("liveForm", live.form(page));
        return populate(page, model);
    }

    @GetMapping(value = "/state.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public LivePage state(@PathVariable UUID raceId) {
        return live.page(raceId);
    }

    @PostMapping
    public String save(@PathVariable UUID raceId, @Valid @ModelAttribute("liveForm") LiveEntryForm form,
                       BindingResult errors, HttpServletResponse response, Model model, RedirectAttributes redirect) {
        int status = HttpServletResponse.SC_BAD_REQUEST;
        if (!errors.hasErrors()) {
            try {
                live.save(raceId, form);
                redirect.addFlashAttribute("successMessage", "Live positions saved.");
                return "redirect:/admin/races/" + raceId + "/live";
            } catch (LiveConflictException conflict) {
                errors.reject("live", conflict.getMessage());
                status = HttpServletResponse.SC_CONFLICT;
            } catch (ValidationException invalid) {
                errors.reject("live", invalid.getMessage());
            }
        }
        response.setStatus(status);
        var page = live.page(raceId);
        live.align(page, form);
        return populate(page, model);
    }

    @PostMapping("/take-over")
    public String takeOver(@PathVariable UUID raceId, RedirectAttributes redirect) {
        try {
            live.takeOver(raceId);
            redirect.addFlashAttribute("successMessage", "Took over the current order in manual mode.");
        } catch (ValidationException failure) {
            redirect.addFlashAttribute("errorMessage", failure.getMessage());
        }
        return "redirect:/admin/races/" + raceId + "/live";
    }

    private String populate(LivePage page, Model model) {
        model.addAttribute("live", page);
        liveLinks.forRace(page.raceId(), ServletUriComponentsBuilder.fromCurrentContextPath().toUriString())
                .ifPresent(link -> model.addAttribute("liveLink", link));
        model.addAttribute("selectedSeasonId", page.seasonId());
        model.addAttribute("pageTitle", "Live positions · Leg " + page.legNumber());
        return "admin/race-live";
    }
}
