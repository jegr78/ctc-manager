package org.ctc.admin.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.InfoGraphicForm;
import org.ctc.admin.service.InfoGraphicAdminService;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ValidationException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/info-graphics")
@RequiredArgsConstructor
public class InfoGraphicController {

    private final InfoGraphicAdminService service;

    @GetMapping
    public String list(@RequestParam(required = false) UUID seasonId, Model model) {
        if (seasonId == null) {
            return service.defaultSeasonId().map(id -> "redirect:/admin/info-graphics?seasonId=" + id)
                    .orElse("redirect:/admin/seasons");
        }
        var page = service.page(seasonId);
        model.addAttribute("season", page.season());
        model.addAttribute("selectedSeasonId", seasonId);
        model.addAttribute("graphics", page.rows());
        model.addAttribute("defaultSets", page.defaultSets());
        model.addAttribute("copySources", page.copySources());
        model.addAttribute("discordUnavailableReason", page.discordUnavailableReason());
        model.addAttribute("pageTitle", "Info graphics");
        return "admin/info-graphics";
    }

    @GetMapping("/new")
    public String create(@RequestParam UUID seasonId, Model model) {
        return form(service.newForm(seasonId), model);
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable UUID id, Model model) {
        return form(service.editForm(id), model);
    }

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute("infoGraphicForm") InfoGraphicForm form, BindingResult binding,
                       Model model, RedirectAttributes redirect) {
        if (binding.hasErrors()) return form(form, model);
        try {
            var saved = service.save(form);
            redirect.addFlashAttribute("successMessage", "Saved \"" + saved.title() + "\".");
            return "redirect:/admin/info-graphics?seasonId=" + form.getSeasonId();
        } catch (ValidationException e) {
            binding.rejectValue("bullets", "infoGraphic.invalid", e.getMessage());
            return form(form, model);
        }
    }

    /** Answers the PNG, or the form with its errors; a null view means the PNG is already written. */
    @PostMapping("/preview")
    public ModelAndView preview(@Valid @ModelAttribute("infoGraphicForm") InfoGraphicForm form, BindingResult binding,
                                Model model, HttpServletResponse response) throws IOException {
        if (binding.hasErrors()) return new ModelAndView(form(form, model), model.asMap());
        byte[] png;
        try {
            png = service.preview(form);
        } catch (ValidationException e) {
            binding.rejectValue("bullets", "infoGraphic.invalid", e.getMessage());
            return new ModelAndView(form(form, model), model.asMap());
        }
        response.setContentType(MediaType.IMAGE_PNG_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getOutputStream().write(png);
        return null;
    }

    @GetMapping("/{id}/image.png")
    public ResponseEntity<byte[]> image(@PathVariable UUID id,
                                        @RequestParam(defaultValue = "false") boolean download) throws IOException {
        var file = service.download(id);
        var disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(file.filename()).build();
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(file.png());
    }

    @PostMapping("/{id}/move")
    public String move(@PathVariable UUID id, @RequestParam String direction) {
        UUID seasonId = service.move(id, "up".equals(direction));
        return "redirect:/admin/info-graphics?seasonId=" + seasonId + "#graphic-" + id;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable UUID id, @RequestParam UUID seasonId, RedirectAttributes redirect) {
        try {
            service.delete(id);
            redirect.addFlashAttribute("successMessage", "Info graphic deleted.");
        } catch (DiscordApiException e) {
            discordError(redirect, e, "Delete info graphic");
        }
        return "redirect:/admin/info-graphics?seasonId=" + seasonId;
    }

    @PostMapping("/defaults")
    public String defaults(@RequestParam UUID seasonId, @RequestParam String set, RedirectAttributes redirect) {
        try {
            service.createDefaults(seasonId, set);
            redirect.addFlashAttribute("successMessage", "Default info graphics added.");
        } catch (ValidationException e) {
            redirect.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/info-graphics?seasonId=" + seasonId;
    }

    @PostMapping("/copy")
    public String copy(@RequestParam UUID seasonId, @RequestParam UUID sourceSeasonId, RedirectAttributes redirect) {
        try {
            service.copyFrom(seasonId, sourceSeasonId);
            redirect.addFlashAttribute("successMessage", "Info graphics copied.");
        } catch (ValidationException e) {
            redirect.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/info-graphics?seasonId=" + seasonId;
    }

    @PostMapping("/{id}/post")
    public String post(@PathVariable UUID id, @RequestParam UUID seasonId, RedirectAttributes redirect) {
        try {
            service.post(id);
            redirect.addFlashAttribute("successMessage", "Info graphic posted to Discord.");
        } catch (BusinessRuleException e) {
            redirect.addFlashAttribute("errorMessage", e.getMessage());
        } catch (DiscordApiException e) {
            discordError(redirect, e, "Post info graphic");
        }
        return "redirect:/admin/info-graphics?seasonId=" + seasonId;
    }

    @PostMapping("/post-all")
    public String postAll(@RequestParam UUID seasonId, RedirectAttributes redirect) {
        try {
            int count = service.postAll(seasonId);
            redirect.addFlashAttribute("successMessage", count + " info graphics posted to Discord.");
        } catch (BusinessRuleException e) {
            redirect.addFlashAttribute("errorMessage", e.getMessage());
        } catch (DiscordApiException e) {
            discordError(redirect, e, "Post all info graphics");
        }
        return "redirect:/admin/info-graphics?seasonId=" + seasonId;
    }

    private String form(InfoGraphicForm form, Model model) {
        model.addAttribute("infoGraphicForm", form);
        model.addAttribute("season", service.season(form.getSeasonId()));
        model.addAttribute("pageTitle", form.getId() == null ? "New info graphic" : "Edit info graphic");
        return "admin/info-graphic-form";
    }

    private static void discordError(RedirectAttributes redirect, DiscordApiException e, String action) {
        String message = switch (e.category()) {
            case TRANSIENT -> DiscordApiExceptionMapper.transientMessage(e);
            case DISABLED -> DiscordApiExceptionMapper.DISABLED_MESSAGE;
            case AUTH -> DiscordApiExceptionMapper.AUTH_MESSAGE;
            case MISSING_PERMISSIONS -> DiscordApiExceptionMapper.MISSING_PERMISSIONS_MESSAGE;
            case NOT_FOUND -> DiscordApiExceptionMapper.NOT_FOUND_MESSAGE;
            case CATEGORY_FULL -> DiscordApiExceptionMapper.CATEGORY_FULL_MESSAGE;
        };
        log.warn("{} failed: category={}", action, e.category());
        redirect.addFlashAttribute("errorMessage", message);
        redirect.addFlashAttribute("errorCategory", e.category().name().toLowerCase().replace('_', '-'));
    }
}
