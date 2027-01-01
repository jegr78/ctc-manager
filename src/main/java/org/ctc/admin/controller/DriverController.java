package org.ctc.admin.controller;

import static org.ctc.util.LogSanitizer.sanitize;

import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.DriverAccountForm;
import org.ctc.admin.dto.DriverForm;
import org.ctc.admin.service.DriverAccountAdminService;
import org.ctc.admin.service.DriverDuplicateService;
import org.ctc.admin.service.DriverListService;
import org.ctc.discord.service.TeamRoleService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.service.DriverMergeService;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.RosterService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/drivers")
@RequiredArgsConstructor
public class DriverController {

    private final DriverService driverService;
    private final DriverMergeService driverMergeService;
    private final DriverListService driverList;
    private final DriverDuplicateService driverDuplicates;
    private final RosterService rosterService;
    private final DriverAccountAdminService driverAccounts;
    private final TeamRoleService teamRoles;

    @GetMapping
    public String list(Model model) {
        var overview = driverList.overview();
        model.addAttribute("drivers", overview.drivers());
        model.addAttribute("teams", overview.teams());
        return "admin/drivers";
    }

    @GetMapping("/duplicates")
    public String duplicates(Model model) {
        model.addAttribute("candidates", driverDuplicates.findCandidates());
        return "admin/driver-duplicates";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable UUID id, Model model) {
        var driver = driverService.findDetailById(id);
        model.addAttribute("driver", driver);
        model.addAttribute("pageTitle", "Driver: " + driver.getPsnId());
        return "admin/driver-detail";
    }

    @GetMapping("/new")
    public String create(Model model) {
        model.addAttribute("driverForm", new DriverForm());
        model.addAttribute("pageTitle", "New Driver");
        return "admin/driver-form";
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        var editData = driverService.getEditFormData(id);
        var driver = editData.driver();
        var form = new DriverForm();
        form.setId(driver.getId());
        form.setPsnId(driver.getPsnId());
        form.setNickname(driver.getNickname());
        form.setActive(driver.isActive());
        form.setAliases(driver.getAliases().stream().map(PsnAlias::getAlias).toList());
        model.addAttribute("driverForm", form);
        model.addAttribute("pageTitle", "Edit Driver");
        model.addAttribute("seasonRows", editData.seasonRows());
        model.addAttribute("seasons", editData.allSeasons());
        model.addAttribute("teams", editData.allTeams());
        model.addAttribute("account", driverAccounts.view(id));
        return "admin/driver-form";
    }

    private void prepareEditor(DriverForm form, Model model) {
        model.addAttribute("pageTitle", form.getId() == null ? "New Driver" : "Edit Driver");
        if (form.getId() == null) return;
        var data = driverService.getEditFormData(form.getId());
        model.addAttribute("seasonRows", data.seasonRows());
        model.addAttribute("seasons", data.allSeasons());
        model.addAttribute("teams", data.allTeams());
        model.addAttribute("account", driverAccounts.view(form.getId()));
    }

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute("driverForm") DriverForm driverForm, BindingResult result,
                       Model model, RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            prepareEditor(driverForm, model);
            return "admin/driver-form";
        }

        driverService.validatePsnId(driverForm.getId(), driverForm.getPsnId())
                .ifPresent(error -> result.rejectValue("psnId", "psnId.conflict", error));
        driverService.validateAliases(driverForm.getId(), driverForm.getPsnId(), driverForm.getAliases())
                .forEach(error -> result.rejectValue("aliases", "alias.conflict", error));
        if (!result.hasErrors()) {
            try {
                driverService.save(driverForm.getId(), driverForm.getPsnId(), driverForm.getNickname(),
                        driverForm.isActive(), driverForm.getAliases());
            } catch (BusinessRuleException e) {
                result.rejectValue("psnId", "psnId.conflict", e.getMessage());
            }
        }
        if (result.hasErrors()) {
            prepareEditor(driverForm, model);
            return "admin/driver-form";
        }
        log.info("Saved driver: {}", sanitize(driverForm.getPsnId()));
        redirectAttributes.addFlashAttribute("successMessage", "Driver saved: " + driverForm.getPsnId());
        return "redirect:/admin/drivers";
    }

    @PostMapping("/{id}/assign")
    public String assignToSeason(@PathVariable UUID id,
                                 @RequestParam UUID seasonId,
                                 @RequestParam UUID teamId,
                                 @RequestParam(defaultValue = "false") boolean moveConfirmed,
                                 RedirectAttributes redirectAttributes) {
        try {
            var message = driverService.assignToSeason(id, seasonId, teamId, moveConfirmed);
            redirectAttributes.addFlashAttribute("successMessage", message);
            RoleFlash.add(redirectAttributes, teamRoles.applyMoves());
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
            redirectAttributes.addFlashAttribute("refusedSeasonId", seasonId);
            redirectAttributes.addFlashAttribute("refusedTeamId", teamId);
        }
        return "redirect:/admin/drivers/" + id + "/edit";
    }

    @PostMapping("/{id}/remove-from-season")
    public String removeFromSeason(@PathVariable UUID id, @RequestParam UUID seasonId,
                                   @RequestParam RosterService.Removal shown, RedirectAttributes redirectAttributes) {
        try {
            redirectAttributes.addFlashAttribute("successMessage", rosterService.removeFromSeason(id, seasonId, shown));
            RoleFlash.add(redirectAttributes, teamRoles.applyMoves());
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/drivers/" + id + "/edit";
    }

    @PostMapping("/{id}/bring-back")
    public String bringBack(@PathVariable UUID id, @RequestParam UUID seasonId, RedirectAttributes redirectAttributes) {
        try {
            redirectAttributes.addFlashAttribute("successMessage", rosterService.bringBack(id, seasonId));
            RoleFlash.add(redirectAttributes, teamRoles.applyMoves());
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/drivers/" + id + "/edit";
    }

    @PostMapping("/{id}/discord-account")
    public String saveDiscordAccount(@PathVariable UUID id, @ModelAttribute DriverAccountForm form, RedirectAttributes redirectAttributes) {
        try {
            var report = driverAccounts.change(id, form.getDiscordUserId(), form.getShown());
            redirectAttributes.addFlashAttribute("successMessage", form.getDiscordUserId().isBlank() ? "Discord account removed" : "Discord account saved");
            RoleFlash.add(redirectAttributes, report);
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
            redirectAttributes.addFlashAttribute("enteredAccount", form.getDiscordUserId());
        }
        return "redirect:/admin/drivers/" + id + "/edit#driver-account";
    }

    @PostMapping("/{id}/not-on-discord")
    public String markNotOnDiscord(@PathVariable UUID id, @RequestParam boolean marked, RedirectAttributes redirectAttributes) {
        try {
            driverAccounts.markNotOnDiscord(id, marked);
            redirectAttributes.addFlashAttribute("successMessage", marked ? "Marked as not on Discord" : "No longer marked as not on Discord");
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/drivers/" + id + "/edit#driver-account";
    }

    @PostMapping("/{id}/discord-role")
    public String giveDiscordRole(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        RoleFlash.add(redirectAttributes, driverAccounts.giveRole(id));
        return "redirect:/admin/drivers/" + id + "/edit#driver-account";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirectAttributes) {
        try {
            driverService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage", "Driver deleted");
        } catch (BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/drivers";
    }

    @GetMapping("/{id}/merge")
    public String mergeForm(@PathVariable UUID id, Model model) {
        var source = driverService.findById(id);
        var allDrivers = driverService.getMergeFormDrivers(id);
        model.addAttribute("source", source);
        model.addAttribute("allDrivers", allDrivers);
        model.addAttribute("pageTitle", "Merge Driver: " + source.getPsnId());
        return "admin/driver-merge";
    }

    @PostMapping("/{id}/merge/preview")
    public String previewMerge(@PathVariable UUID id, @RequestParam UUID targetId,
                               RedirectAttributes redirectAttributes, Model model) {
        try {
            var source = driverService.findById(id);
            var target = driverService.findById(targetId);
            var preview = driverMergeService.previewMerge(id, targetId);
            model.addAttribute("source", source);
            model.addAttribute("target", target);
            model.addAttribute("preview", preview);
            model.addAttribute("pageTitle", "Merge Driver: " + source.getPsnId());
            return "admin/driver-merge";
        } catch (EntityNotFoundException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Merge failed: " + e.getMessage());
            return "redirect:/admin/drivers/" + id + "/merge";
        }
    }

    @PostMapping("/{id}/merge")
    public String executeMerge(@PathVariable UUID id, @RequestParam UUID targetId,
                               RedirectAttributes redirectAttributes) {
        try {
            var source = driverService.findById(id);
            var target = driverService.findById(targetId);
            var result = driverMergeService.merge(id, targetId);
            int total = result.seasonDrivers() + result.raceLineups() + result.raceResults() + result.aliasesReassigned();
            int dropped = result.seasonDriversDropped() + result.raceLineupsDropped() + result.raceResultsDropped();
            redirectAttributes.addFlashAttribute("successMessage",
                    "Driver merged: " + source.getPsnId() + " into " + target.getPsnId()
                    + " — " + total + " references reassigned, " + dropped + " duplicates resolved");
            RoleFlash.add(redirectAttributes, teamRoles.applyMoves());
            return "redirect:/admin/drivers/" + targetId;
        } catch (EntityNotFoundException | BusinessRuleException e) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Merge failed: " + e.getMessage());
            return "redirect:/admin/drivers";
        }
    }
}
