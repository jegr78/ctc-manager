package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DriverAccountsForm;
import org.ctc.admin.service.DriverAccountAdminService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Links the drivers of a team with their Discord accounts. */
@Controller
@RequestMapping("/admin/drivers/discord-accounts")
@RequiredArgsConstructor
public class DriverAccountController {

	private final DriverAccountAdminService service;

	@GetMapping
	public String team(@RequestParam(required = false) UUID teamId, Model model) {
		model.addAttribute("page", service.teamPage(teamId));
		return "admin/driver-accounts";
	}

	@PostMapping
	public String save(@ModelAttribute DriverAccountsForm form, RedirectAttributes redirect) {
		var outcome = service.linkTeam(form);
		if (!outcome.message().isEmpty()) redirect.addFlashAttribute("successMessage", outcome.message());
		RoleFlash.add(redirect, outcome.roles());
		redirect.addFlashAttribute("refusals", outcome.refusals());
		redirect.addAttribute("teamId", form.getTeamId());
		return "redirect:/admin/drivers/discord-accounts";
	}
}
