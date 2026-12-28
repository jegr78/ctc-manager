package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.CommunityLinkForm;
import org.ctc.admin.dto.CommunityLinkRow;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.domain.service.CommunityLinkService.Direction;
import org.springframework.dao.ConcurrencyFailureException;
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
@RequestMapping("/admin/community-links")
@RequiredArgsConstructor
public class CommunityLinkController {

    private static final String FORM = "admin/community-link-form";
    private static final String EDIT = "Edit community link";
    private static final String LIST = "redirect:/admin/community-links";

    private static final String CONFLICT = "Someone else changed the links at the same moment. Nothing was saved, try again.";

    private final CommunityLinkService links;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("links", CommunityLinkRow.of(links.list(), (UUID) model.getAttribute("movedId"),
                Boolean.TRUE.equals(model.getAttribute("movedUp"))));
        return "admin/community-links";
    }

    @GetMapping("/new")
    public String create(Model model) {
        return form(new CommunityLinkForm(), model);
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        return form(CommunityLinkForm.of(links.find(id)), model);
    }

    @PostMapping("/save")
    public String save(@ModelAttribute("communityLinkForm") CommunityLinkForm form, BindingResult binding, Model model, RedirectAttributes redirect) {
        if (binding.hasErrors()) {
            model.addAttribute("errorMessage", "This link cannot be identified. Go back to the list and open it again.");
            form(form, model);
            model.addAttribute("pageTitle", EDIT);
            return FORM;
        }
        try {
            var saved = links.save(form.getId(), form.getName(), form.getUrl());
            redirect.addFlashAttribute("successMessage", "Saved \"" + saved.getName() + "\".");
            return LIST;
        } catch (CommunityLinkException refused) {
            refused.getErrors().forEach((field, message) -> binding.rejectValue(field, "communityLink", message));
            return form(form, model);
        } catch (ConcurrencyFailureException conflict) {
            model.addAttribute("errorMessage", CONFLICT);
            return form(form, model);
        }
    }

    @PostMapping("/{id}/move")
    public String move(@PathVariable UUID id, @RequestParam Direction direction, @RequestParam int position, RedirectAttributes redirect) {
        try {
            var moved = links.move(id, direction, position);
            if (moved.current()) {
                redirect.addFlashAttribute("successMessage", "\"" + moved.name() + "\" is now number " + moved.number() + " of " + moved.total() + ".");
                redirect.addFlashAttribute("movedId", id);
                redirect.addFlashAttribute("movedUp", direction == Direction.UP);
            } else {
                redirect.addFlashAttribute("warningMessage", "The order has changed in the meantime. Check the list and move the link again.");
            }
        } catch (ConcurrencyFailureException conflict) {
            redirect.addFlashAttribute("errorMessage", CONFLICT);
        }
        return LIST;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirect) {
        try {
            links.delete(id);
            redirect.addFlashAttribute("successMessage", "Community link deleted.");
        } catch (ConcurrencyFailureException conflict) {
            redirect.addFlashAttribute("errorMessage", CONFLICT);
        }
        return LIST;
    }

    private static String form(CommunityLinkForm form, Model model) {
        model.addAttribute("communityLinkForm", form);
        model.addAttribute("pageTitle", form.getId() == null ? "New community link" : EDIT);
        return FORM;
    }
}
