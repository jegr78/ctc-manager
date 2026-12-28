package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.CommunityLinkForm;
import org.ctc.admin.dto.CommunityLinkRow;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.service.CommunityLinkService;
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

    private static final String LIST = "redirect:/admin/community-links";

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
        if (binding.hasErrors()) return form(form, model);
        try {
            var saved = links.save(form.getId(), form.getName(), form.getUrl());
            redirect.addFlashAttribute("successMessage", "Saved \"" + saved.getName() + "\".");
            return LIST;
        } catch (CommunityLinkException refused) {
            refused.getErrors().forEach((field, message) -> binding.rejectValue(field, "communityLink", message));
            return form(form, model);
        }
    }

    @PostMapping("/{id}/move")
    public String move(@PathVariable UUID id, @RequestParam String direction, RedirectAttributes redirect) {
        boolean up = "up".equals(direction);
        var position = links.move(id, up);
        redirect.addFlashAttribute("successMessage", "\"" + position.name() + "\" is now number " + position.number() + " of " + position.total() + ".");
        redirect.addFlashAttribute("movedId", id);
        redirect.addFlashAttribute("movedUp", up);
        return LIST;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, RedirectAttributes redirect) {
        links.delete(id);
        redirect.addFlashAttribute("successMessage", "Community link deleted.");
        return LIST;
    }

    private static String form(CommunityLinkForm form, Model model) {
        model.addAttribute("communityLinkForm", form);
        model.addAttribute("pageTitle", form.getId() == null ? "New community link" : "Edit community link");
        return "admin/community-link-form";
    }
}
