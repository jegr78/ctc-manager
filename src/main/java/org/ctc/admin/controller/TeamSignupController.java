package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/signups")
@RequiredArgsConstructor
public class TeamSignupController {

    private static final String FORM = "reviewForm";

    private final TeamSignupDecisionService decisions;
    private final SeasonManagementService seasons;

    @GetMapping
    public String list(@RequestParam(required = false) UUID seasonId, Model model) {
        model.addAttribute("seasons", seasons.findAllNewestFirst());
        model.addAttribute("seasonId", seasonId);
        model.addAttribute("groups", decisions.groups(seasonId));
        return "admin/signups";
    }

    @GetMapping("/{id}")
    public String review(@PathVariable UUID id, Model model) {
        var options = decisions.teamOptions(id);
        model.addAttribute(FORM, SignupReviewForm.of(decisions.find(id), !options.matches().isEmpty()));
        return reviewPage(id, model);
    }

    @PostMapping("/{id}/approve")
    public String approve(@PathVariable UUID id, @ModelAttribute(FORM) SignupReviewForm form, BindingResult result,
                          Model model, RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) return reviewPage(id, model);
        try {
            var place = decisions.approve(id, form);
            redirectAttributes.addFlashAttribute("successMessage", "Approved: " + place.getTeam().getShortName());
        } catch (BusinessRuleException refusal) {
            return refused(id, refusal, result, model, redirectAttributes);
        }
        return reviewUrl(id);
    }

    @PostMapping("/{id}/reject")
    public String reject(@PathVariable UUID id, @ModelAttribute(FORM) SignupReviewForm form, BindingResult result,
                         Model model, RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) return reviewPage(id, model);
        try {
            decisions.reject(id, form.getReason());
            redirectAttributes.addFlashAttribute("successMessage", "Signup rejected");
        } catch (BusinessRuleException refusal) {
            return refused(id, refusal, result, model, redirectAttributes);
        }
        return reviewUrl(id);
    }

    @PostMapping("/{id}/reopen")
    public String reopen(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            decisions.reopen(id);
            redirectAttributes.addFlashAttribute("successMessage", "Signup reopened");
        } catch (BusinessRuleException refusal) {
            redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
        }
        return reviewUrl(id);
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            decisions.delete(id);
        } catch (BusinessRuleException refusal) {
            redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
            return reviewUrl(id);
        }
        redirectAttributes.addFlashAttribute("successMessage", "Signup deleted");
        return "redirect:/admin/signups";
    }

    /** An open signup shows the form again as it was entered; one that was decided meanwhile shows its decision. */
    private String refused(UUID id, BusinessRuleException refusal, BindingResult result, Model model, RedirectAttributes redirectAttributes) {
        if (decisions.find(id).getStatus() != SignupStatus.OPEN) {
            redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
            return reviewUrl(id);
        }
        if (refusal instanceof SignupRejectedException rejected && rejected.getField() != null) {
            result.rejectValue(rejected.getField(), "signup.refused", refusal.getMessage());
        } else {
            result.reject("signup.refused", refusal.getMessage());
        }
        return reviewPage(id, model);
    }

    private String reviewPage(UUID id, Model model) {
        var signup = decisions.find(id);
        model.addAttribute("signup", signup);
        model.addAttribute("open", signup.getStatus() == SignupStatus.OPEN);
        model.addAttribute("rejected", signup.getStatus() == SignupStatus.REJECTED);
        model.addAttribute("hasLogo", decisions.hasLogo(signup));
        model.addAttribute("teams", decisions.teamOptions(id));
        return "admin/signup-review";
    }

    private static String reviewUrl(UUID id) {
        return "redirect:/admin/signups/" + id;
    }
}
