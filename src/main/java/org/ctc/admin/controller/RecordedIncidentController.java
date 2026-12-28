package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RecordedIncidentForm;
import org.ctc.admin.service.RecordedIncidentAdminService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RecordedIncidentException;
import org.ctc.domain.service.RecordedIncidentService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequiredArgsConstructor
public class RecordedIncidentController {

    private static final String SECTION = "#incidents";

    private final RecordedIncidentService incidents;
    private final RecordedIncidentAdminService pages;

    @GetMapping("/admin/races/{raceId}/recorded-incidents/new")
    public String create(@PathVariable UUID raceId, @RequestParam(required = false) UUID reportingTeamId, Model model) {
        var page = pages.newPage(raceId);
        model.addAttribute("recordedIncidentForm", pages.form(page, reportingTeamId));
        return render(page, model);
    }

    @PostMapping("/admin/races/{raceId}/recorded-incidents")
    public String store(@PathVariable UUID raceId, @ModelAttribute("recordedIncidentForm") RecordedIncidentForm form, BindingResult result,
                        @RequestParam(defaultValue = "false") boolean another, Model model, RedirectAttributes redirect) {
        if (!result.hasErrors()) {
            try {
                var stored = incidents.create(raceId, form.getRaceId() == null ? raceId : form.getRaceId(), form.getReportingTeamId(),
                        form.chosenNumber(), form.values());
                redirect.addFlashAttribute("successMessage", "Incident " + stored.getCaseNumber() + " saved");
                if (!another) return "redirect:" + pages.pathOf(stored.getRace()) + SECTION;
                if (stored.getReportingTeam() != null) redirect.addAttribute("reportingTeamId", stored.getReportingTeam().getId());
                return "redirect:/admin/races/" + stored.getRace().getId() + "/recorded-incidents/new";
            } catch (BusinessRuleException refused) {
                refuse(refused, result);
            }
        }
        return render(pages.newPage(raceId), model);
    }

    @GetMapping("/admin/recorded-incidents/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        return render(pages.editPage(id), model);
    }

    @PostMapping("/admin/recorded-incidents/{id}")
    public String update(@PathVariable UUID id, @ModelAttribute("recordedIncidentForm") RecordedIncidentForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        if (!result.hasErrors()) {
            try {
                var stored = incidents.update(id, form.getRaceId(), form.getReportingTeamId(), form.getNumber(), form.values());
                redirect.addFlashAttribute("successMessage", "Incident " + stored.getCaseNumber() + " saved");
                return "redirect:" + pages.pathOf(stored.getRace()) + SECTION;
            } catch (BusinessRuleException refused) {
                refuse(refused, result);
            }
        }
        return render(pages.editPage(id), model);
    }

    @PostMapping("/admin/recorded-incidents/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirect) {
        var race = incidents.delete(id);
        redirect.addFlashAttribute("successMessage", "Incident deleted");
        return "redirect:" + pages.pathOf(race) + SECTION;
    }

    private static void refuse(BusinessRuleException refused, BindingResult result) {
        if (refused instanceof RecordedIncidentException fields) {
            fields.getErrors().forEach((field, message) -> result.rejectValue(field, "incident", message));
        } else {
            result.reject("incident", refused.getMessage());
        }
    }

    private String render(RecordedIncidentAdminService.FormPage page, Model model) {
        model.addAttribute("page", page);
        model.addAttribute("race", page.race());
        if (model.getAttribute("recordedIncidentForm") instanceof RecordedIncidentForm submitted) submitted.keepUnlisted(page.drivers());
        else model.addAttribute("recordedIncidentForm", pages.form(page));
        return "admin/recorded-incident-form";
    }
}
