package org.ctc.admin.controller;

import static org.springframework.util.StringUtils.hasText;

import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.TeamForm;
import org.ctc.discord.DiscordRoleCache;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.TeamParentException;
import org.ctc.domain.service.TeamManagementService;
import org.ctc.domain.service.TeamParentService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/teams")
@RequiredArgsConstructor
public class TeamController {

	private final TeamManagementService teamManagementService;
	private final TeamParentService teamParentService;
	private final DiscordRoleCache discordRoleCache;

	@GetMapping
	public String list(Model model) {
		model.addAttribute("parentTeams", teamManagementService.findParentTeamsSorted());
		return "admin/teams";
	}

	@GetMapping("/{id}")
	public String detail(@PathVariable UUID id, Model model) {
		var data = teamManagementService.getTeamDetailData(id);
		model.addAttribute("team", data.team());
		model.addAttribute("seasons", data.seasons());
		model.addAttribute("seasonDriverGroups", data.seasonDriverGroups());
		model.addAttribute("seasonsWithoutDrivers", data.seasonsWithoutDrivers());
		model.addAttribute("pageTitle", "Team: " + data.team().getShortName());
		return "admin/team-detail";
	}

	@GetMapping("/new")
	public String create(Model model) {
		var form = new TeamForm();
		model.addAttribute("teamForm", form);
		return formPage(form, model);
	}

	@GetMapping("/{id}/edit")
	public String edit(@PathVariable UUID id, Model model) {
		var team = teamManagementService.findById(id);
		var form = new TeamForm();
		form.setId(team.getId());
		form.setName(team.getName());
		form.setShortName(team.getShortName());
		form.setPrimaryColor(team.getPrimaryColor());
		form.setSecondaryColor(team.getSecondaryColor());
		form.setAccentColor(team.getAccentColor());
		form.setDiscordRoleId(team.getDiscordRoleId());
		if (team.isSubTeam()) {
			form.setParentTeamId(team.getParentTeam().getId());
			form.setLoadedParentTeamId(team.getParentTeam().getId());
		}
		model.addAttribute("teamForm", form);
		return formPage(form, model);
	}

	private String formPage(TeamForm form, Model model) {
		model.addAttribute("pageTitle", form.getId() == null ? "New Team" : "Edit Team");
		if (form.getId() != null) {
			model.addAttribute("team", teamManagementService.findById(form.getId()));
			var parentField = teamParentService.field(form.getId(), form.getParentTeamId());
			if (!parentField.chosenEffects().isEmpty()) form.dropForeignConfirmation();
			model.addAttribute("parentField", parentField);
		}
		model.addAttribute("discordRoles", discordRoleCache.snapshot());
		return "admin/team-form";
	}

	@PostMapping("/save")
	public String save(@Valid @ModelAttribute("teamForm") TeamForm form, BindingResult result,
	                   Model model, RedirectAttributes redirectAttributes) {
		if (result.hasErrors()) {
			return formPage(form, model);
		}
		try {
			teamManagementService.save(form);
			redirectAttributes.addFlashAttribute("successMessage", "Team saved: " + form.getName());
		} catch (TeamParentException refusal) {
			form.setParentChangeConfirmed(form.isParentChangeConfirmed() && !TeamParentException.CONFIRMATION.equals(refusal.getField()));
			result.rejectValue(refusal.getField(), "team.parent.refused", refusal.getMessage());
			return formPage(form, model);
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/teams";
	}

	@PostMapping("/{id}/logo")
	public String uploadLogo(@PathVariable UUID id, @RequestParam MultipartFile logo,
	                         RedirectAttributes redirectAttributes) {
		try {
			teamManagementService.uploadLogo(id, logo);
			redirectAttributes.addFlashAttribute("successMessage", "Logo updated");
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/teams/" + id + "/edit";
	}

	@PostMapping("/{id}/add-sub-team")
	public String addSubTeam(@PathVariable UUID id,
	                         @RequestParam String subName,
	                         @RequestParam String subShortName,
	                         RedirectAttributes redirectAttributes) {
		if (!hasText(subName) || !hasText(subShortName)) {
			redirectAttributes.addFlashAttribute("errorMessage", "Name and short name must not be blank");
			return "redirect:/admin/teams/" + id + "/edit";
		}
		try {
			teamManagementService.addSubTeam(id, subName, subShortName);
			redirectAttributes.addFlashAttribute("successMessage", "Sub-team added: " + subShortName);
		} catch (TeamParentException refusal) {
			redirectAttributes.addFlashAttribute("errorMessage", refusal.getMessage());
		}
		return "redirect:/admin/teams/" + id + "/edit";
	}

	@PostMapping("/{id}/remove-sub-team")
	public String removeSubTeam(@PathVariable UUID id,
	                            @RequestParam UUID subTeamId,
	                            RedirectAttributes redirectAttributes) {
		try {
			teamManagementService.removeSubTeam(id, subTeamId);
			redirectAttributes.addFlashAttribute("successMessage", "Sub-team removed");
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/teams/" + id + "/edit";
	}

	@PostMapping("/{id}/delete")
	public String delete(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
		try {
			teamManagementService.delete(id);
			redirectAttributes.addFlashAttribute("successMessage", "Team deleted");
		} catch (BusinessRuleException e) {
			redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
		}
		return "redirect:/admin/teams";
	}
}
