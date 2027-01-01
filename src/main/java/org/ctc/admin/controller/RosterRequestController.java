package org.ctc.admin.controller;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RosterDecisionForm;
import org.ctc.admin.dto.RosterRequestFilter;
import org.ctc.admin.service.RosterRequestAdminService;
import org.ctc.discord.service.TeamRoleService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.SeasonManagementService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/roster-requests")
@RequiredArgsConstructor
public class RosterRequestController {

	private final RosterRequestAdminService service;
	private final SeasonManagementService seasons;
	private final TeamRoleService roles;

	/** Without a season in the address the page opens with the active one. */
	@GetMapping(params = "!seasonId")
	public String activeSeason(RosterRequestFilter filter, Model model) {
		return list(filter.withSeason(seasons.findActiveSeason().map(Season::getId).orElse(null)), model);
	}

	@GetMapping(params = "seasonId")
	public String list(RosterRequestFilter filter, Model model) {
		return page(service.overview(filter), model);
	}

	@PostMapping("/approve-selected")
	public String approveSelected(RosterRequestFilter filter, @RequestParam(required = false) String generation,
	                              @RequestParam(defaultValue = "") List<String> selected, Principal principal, RedirectAttributes redirect) {
		try {
			var outcome = service.approveSelected(selected, generation, principal);
			if (outcome.done() > 0) {
				redirect.addFlashAttribute("successMessage", "Approved " + outcome.done() + (outcome.done() == 1 ? " request" : " requests"));
			}
			if (!outcome.notes().isEmpty()) redirect.addFlashAttribute("warningMessage", "Not approved: " + String.join("; ", outcome.notes()) + ".");
		} catch (BusinessRuleException refused) {
			redirect.addFlashAttribute("errorMessage", refused.getMessage());
		} finally {
			// An error can come after some requests were approved.
			RoleFlash.add(redirect, roles.applyMoves());
		}
		return redirect(filter, redirect);
	}

	@PostMapping("/{id}/approve")
	public String approve(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, RosterRequestFilter filter, Principal principal,
	                      Model model, RedirectAttributes redirect) {
		return decide(id, form, filter, () -> {
			var approval = service.approve(id, form, principal);
			redirect.addFlashAttribute(approval.decided() ? "successMessage" : "warningMessage", approval.message());
			RoleFlash.add(redirect, roles.applyMoves());
		}, model, redirect);
	}

	@PostMapping("/{id}/reject")
	public String reject(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, RosterRequestFilter filter, Principal principal,
	                     Model model, RedirectAttributes redirect) {
		return decide(id, form, filter, () -> redirect.addFlashAttribute("successMessage", service.reject(id, form, principal)), model, redirect);
	}

	@PostMapping("/{id}/close")
	public String close(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, RosterRequestFilter filter, Principal principal,
	                    Model model, RedirectAttributes redirect) {
		return decide(id, form, filter, () -> redirect.addFlashAttribute("successMessage", service.close(id, form, principal)), model, redirect);
	}

	/** After a refusal an open request shows its form as it was submitted; a decided one has none any more. */
	private String decide(UUID id, RosterDecisionForm form, RosterRequestFilter filter, Runnable decision, Model model, RedirectAttributes redirect) {
		try {
			decision.run();
		} catch (BusinessRuleException refused) {
			var overview = service.overview(filter, id, form, refused.getMessage());
			if (overview.shows(id)) {
				model.addAttribute("errorMessage", refused.getMessage());
				return page(overview, model);
			}
			redirect.addFlashAttribute("errorMessage", refused.getMessage());
		}
		return redirect(filter, redirect);
	}

	private String page(RosterRequestAdminService.Overview overview, Model model) {
		model.addAttribute("seasons", seasons.findAllNewestFirst());
		model.addAttribute("page", overview);
		model.addAttribute("managers", service.managers(overview));
		model.addAttribute("accountFields", service.accountFields(overview));
		return "admin/roster-requests";
	}

	private static String redirect(RosterRequestFilter filter, RedirectAttributes redirect) {
		redirect.addAllAttributes(filter.parameters());
		return "redirect:/admin/roster-requests";
	}
}
