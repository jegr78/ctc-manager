package org.ctc.admin.controller;

import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RacecastDraftView;
import org.ctc.admin.dto.RacecastKeyForm;
import org.ctc.admin.dto.RacecastKeyView;
import org.ctc.domain.exception.ValidationException;
import org.ctc.racecast.RacecastKeyService;
import org.ctc.racecast.RacecastResultService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** The racecast page: league service keys and the open result drafts. */
@Controller
@RequestMapping("/admin/racecast")
@RequiredArgsConstructor
public class RacecastAdminController {

    private final RacecastKeyService keys;
    private final RacecastResultService results;

    @GetMapping
    public String list(Model model) {
        if (!model.containsAttribute("racecastKeyForm")) {
            model.addAttribute("racecastKeyForm", new RacecastKeyForm());
        }
        return page(model);
    }

    @PostMapping("/keys")
    public String issue(@Valid @ModelAttribute("racecastKeyForm") RacecastKeyForm form, BindingResult binding,
                        Model model, RedirectAttributes redirect) {
        if (binding.hasErrors()) {
            return page(model);
        }
        try {
            var issued = keys.issue(form.getLabel());
            redirect.addFlashAttribute("issuedKey", issued);
            return "redirect:/admin/racecast";
        } catch (ValidationException e) {
            binding.rejectValue("label", "racecast.label", e.getMessage());
            return page(model);
        }
    }

    @PostMapping("/keys/{id}/revoke")
    public String revoke(@PathVariable UUID id, RedirectAttributes redirect) {
        keys.revoke(id);
        redirect.addFlashAttribute("successMessage", "Key revoked. racecast profiles using it are rejected from now on.");
        return "redirect:/admin/racecast";
    }

    @PostMapping("/drafts/{id}/discard")
    public String discard(@PathVariable UUID id, RedirectAttributes redirect) {
        results.discard(id);
        redirect.addFlashAttribute("successMessage", "racecast draft discarded. Nothing was stored.");
        return "redirect:/admin/racecast";
    }

    private String page(Model model) {
        model.addAttribute("racecastKeys", keys.list().stream().map(RacecastKeyView::of).toList());
        model.addAttribute("racecastDrafts", results.openDrafts().stream().map(RacecastDraftView::of).toList());
        model.addAttribute("racecastServiceUrl", ServletUriComponentsBuilder.fromCurrentContextPath().path("/racecast").toUriString());
        return "admin/racecast";
    }
}
