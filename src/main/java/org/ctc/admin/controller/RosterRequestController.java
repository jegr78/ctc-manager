package org.ctc.admin.controller;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RosterDecisionForm;
import org.ctc.admin.service.RosterRequestAdminService;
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

	@GetMapping(params = "!seasonId")
	public String activeSeason(Model model) {
		return list(seasons.findActiveSeason().map(Season::getId).orElse(null), model);
	}

	/** An empty season means all of them. */
	@GetMapping(params = "seasonId")
	public String list(@RequestParam(required = false) UUID seasonId, Model model) {
		return page(service.page(seasonId), model);
	}

	@PostMapping("/approve-selected")
	public String approveSelected(@RequestParam(required = false) UUID seasonId, @RequestParam(required = false) String generation,
	                              @RequestParam(defaultValue = "") List<String> selected, Principal principal, RedirectAttributes redirect) {
		try {
			var outcome = service.approveSelected(selected, generation, principal);
			if (outcome.done() > 0) {
				redirect.addFlashAttribute("successMessage", "Approved " + outcome.done() + (outcome.done() == 1 ? " request" : " requests"));
			}
			if (!outcome.notes().isEmpty()) redirect.addFlashAttribute("warningMessage", "Not approved: " + String.join("; ", outcome.notes()) + ".");
		} catch (BusinessRuleException refused) {
			redirect.addFlashAttribute("errorMessage", refused.getMessage());
		}
		return redirect(seasonId, redirect);
	}

	@PostMapping("/{id}/approve")
	public String approve(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, Principal principal, Model model, RedirectAttributes redirect) {
		return decide(id, form, () -> {
			var approval = service.approve(id, form, principal);
			redirect.addFlashAttribute(approval.decided() ? "successMessage" : "warningMessage", approval.message());
		}, model, redirect);
	}

	@PostMapping("/{id}/reject")
	public String reject(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, Principal principal, Model model, RedirectAttributes redirect) {
		return decide(id, form, () -> redirect.addFlashAttribute("successMessage", service.reject(id, form, principal)), model, redirect);
	}

	@PostMapping("/{id}/close")
	public String close(@PathVariable UUID id, @ModelAttribute RosterDecisionForm form, Principal principal, Model model, RedirectAttributes redirect) {
		return decide(id, form, () -> redirect.addFlashAttribute("successMessage", service.close(id, form, principal)), model, redirect);
	}

	/** After a refusal an open request shows its form as it was submitted; a decided one has none any more. */
	private String decide(UUID id, RosterDecisionForm form, Runnable decision, Model model, RedirectAttributes redirect) {
		try {
			decision.run();
		} catch (BusinessRuleException refused) {
			var page = service.page(form.getSeasonId(), id, form, refused.getMessage());
			if (page.shows(id)) {
				model.addAttribute("errorMessage", refused.getMessage());
				return page(page, model);
			}
			redirect.addFlashAttribute("errorMessage", refused.getMessage());
		}
		return redirect(form.getSeasonId(), redirect);
	}

	private String page(RosterRequestAdminService.Page page, Model model) {
		model.addAttribute("seasons", seasons.findAllNewestFirst());
		model.addAttribute("page", page);
		return "admin/roster-requests";
	}

	private static String redirect(UUID seasonId, RedirectAttributes redirect) {
		redirect.addAttribute("seasonId", seasonId == null ? "" : seasonId.toString());
		return "redirect:/admin/roster-requests";
	}
}
