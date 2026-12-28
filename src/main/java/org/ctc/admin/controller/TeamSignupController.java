package org.ctc.admin.controller;

import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.MemberSearchAnswer;
import org.ctc.admin.dto.SignupEntryForm;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.service.GuildMemberSearch;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.ctc.domain.service.TeamSignupService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    private static final String ENTRY = "entryForm";
    private static final String REFUSED = "signup.refused";

    private final TeamSignupDecisionService decisions;
    private final TeamSignupService signups;
    private final SeasonManagementService seasons;
    private final GuildMemberSearch members;

    @GetMapping
    public String list(@RequestParam(required = false) UUID seasonId, Model model) {
        model.addAttribute("seasons", seasons.findAllNewestFirst());
        model.addAttribute("seasonId", seasonId);
        model.addAttribute("groups", decisions.groups(seasonId));
        return "admin/signups";
    }

    @GetMapping("/new")
    public String newSignup(@RequestParam(required = false) UUID seasonId, Model model) {
        var form = signups.newEntry(seasonId);
        model.addAttribute(ENTRY, form);
        return entryPage(form, model);
    }

    @PostMapping
    public String add(@ModelAttribute(ENTRY) SignupEntryForm form, BindingResult result, Model model, RedirectAttributes redirectAttributes) {
        try {
            signups.requireLogoSize(form);
            if (result.hasErrors()) return entryPage(form, model);
            var signup = signups.enter(form);
            redirectAttributes.addFlashAttribute("successMessage", "Signup added: " + signup.getShortName());
            return reviewUrl(signup.getId());
        } catch (SignupRejectedException refusal) {
            // A refused logo is not sent back, because the page could only offer it again.
            if ("logo".equals(refusal.getField())) form.setLogo(null);
            mark(result, refusal.getField(), refusal);
            return entryPage(form, model);
        }
    }

    private String entryPage(SignupEntryForm form, Model model) {
        form.offerMissingRoles();
        model.addAttribute("seasons", seasons.findAllNewestFirst());
        return "admin/signup-new";
    }

    private static void mark(BindingResult result, String field, BusinessRuleException refusal) {
        if (field != null) {
            result.rejectValue(field, REFUSED, refusal.getMessage());
        } else {
            result.reject(REFUSED, refusal.getMessage());
        }
    }

    @PostMapping("/reject-open")
    public String rejectOpen(@RequestParam UUID seasonId, @RequestParam(defaultValue = "") Set<UUID> signupIds,
                             @RequestParam(defaultValue = "") String reason, RedirectAttributes redirectAttributes) {
        try {
            int rejected = decisions.rejectOpen(seasonId, signupIds, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Rejected " + rejected + (rejected == 1 ? " signup" : " signups"));
        } catch (BusinessRuleException refusal) {
            redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
        }
        redirectAttributes.addAttribute("seasonId", seasonId);
        return "redirect:/admin/signups";
    }

    @PostMapping("/delete-rejected")
    public String deleteRejected(@RequestParam UUID seasonId, @RequestParam(defaultValue = "") Set<UUID> signupIds,
                                 RedirectAttributes redirectAttributes) {
        int deleted = decisions.deleteRejected(seasonId, signupIds);
        redirectAttributes.addFlashAttribute("successMessage", "Deleted " + deleted + (deleted == 1 ? " signup" : " signups"));
        redirectAttributes.addAttribute("seasonId", seasonId);
        return "redirect:/admin/signups";
    }

    @GetMapping("/{id}")
    public String review(@PathVariable UUID id, Model model) {
        var signup = decisions.find(id);
        var options = decisions.teamOptions(signup.getName(), signup.getShortName());
        model.addAttribute(FORM, SignupReviewForm.of(signup, options.matchIds()));
        return reviewPage(signup, options, model);
    }

    @GetMapping("/members")
    public ResponseEntity<MemberSearchAnswer> members(@RequestParam(defaultValue = "") String query) {
        try {
            return memberAnswer(HttpStatus.OK, MemberSearchAnswer.of(members.search(query)));
        } catch (BusinessRuleException refusal) {
            return memberAnswer(HttpStatus.BAD_REQUEST, MemberSearchAnswer.failed(refusal.getMessage()));
        } catch (DiscordApiException failure) {
            return memberAnswer(HttpStatus.BAD_GATEWAY, MemberSearchAnswer.failed(failure.getMessage()));
        }
    }

    private static ResponseEntity<MemberSearchAnswer> memberAnswer(HttpStatus status, MemberSearchAnswer answer) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(answer);
    }

    @PostMapping("/{id}/approve")
    public String approve(@PathVariable UUID id, @ModelAttribute(FORM) SignupReviewForm form, BindingResult result,
                          Model model, RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) return enteredPage(id, form, result, model);
        try {
            var place = decisions.approve(id, form);
            redirectAttributes.addFlashAttribute("successMessage", "Approved: " + place.getTeam().getShortName());
        } catch (BusinessRuleException refusal) {
            return refused(id, refusal, form, result, model, redirectAttributes);
        }
        return reviewUrl(id);
    }

    @PostMapping("/{id}/reject")
    public String reject(@PathVariable UUID id, @ModelAttribute(FORM) SignupReviewForm form, BindingResult result,
                         Model model, RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) return enteredPage(id, form, result, model);
        try {
            decisions.reject(id, form.getReason());
            redirectAttributes.addFlashAttribute("successMessage", "Signup rejected");
        } catch (BusinessRuleException refusal) {
            return refused(id, refusal, form, result, model, redirectAttributes);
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
    private String refused(UUID id, BusinessRuleException refusal, SignupReviewForm form, BindingResult result,
                           Model model, RedirectAttributes redirectAttributes) {
        if (decisions.find(id).getStatus() != SignupStatus.OPEN) {
            redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
            return reviewUrl(id);
        }
        var rejected = refusal instanceof SignupRejectedException typed ? typed : null;
        var options = decisions.teamOptions(form.getName(), form.getShortName());
        // enteredPage marks an overlooked match itself, unless the match is gone again.
        boolean markedLater = rejected != null && rejected.getReason() == Reason.OVERLOOKED_MATCH && form.overlooksMatch(options);
        if (!markedLater) mark(result, rejected == null ? null : rejected.getField(), refusal);
        return enteredPage(id, form, options, result, model);
    }

    private String enteredPage(UUID id, SignupReviewForm form, BindingResult result, Model model) {
        return enteredPage(id, form, decisions.teamOptions(form.getName(), form.getShortName()), result, model);
    }

    /** Shows the entered form with the matches of the entered name; "New team" is chosen again once one of them is new to the owner. */
    private String enteredPage(UUID id, SignupReviewForm form, SignupTeamOptions options, BindingResult result, Model model) {
        if (form.overlooksMatch(options)) {
            form.setTeamChoice("");
            result.rejectValue("teamChoice", REFUSED, TeamSignupDecisionService.OVERLOOKED_MATCH);
        }
        form.setShownMatches(options.matchIds());
        return reviewPage(decisions.find(id), options, model);
    }

    private String reviewPage(TeamSignup signup, SignupTeamOptions options, Model model) {
        model.addAttribute("signup", signup);
        model.addAttribute("open", signup.getStatus() == SignupStatus.OPEN);
        model.addAttribute("rejected", signup.getStatus() == SignupStatus.REJECTED);
        model.addAttribute("hasLogo", decisions.hasLogo(signup));
        model.addAttribute("teams", options);
        return "admin/signup-review";
    }

    private static String reviewUrl(UUID id) {
        return "redirect:/admin/signups/" + id;
    }
}
