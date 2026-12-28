package org.ctc.dataimport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/import/incidents")
@RequiredArgsConstructor
public class IncidentImportController {

    private static final String VIEW = "admin/incident-import";

    private final IncidentImportService imports;

    @GetMapping
    public String form() {
        return VIEW;
    }

    @PostMapping("/preview")
    public String preview(@RequestParam("file") MultipartFile file, Model model) throws IOException {
        try {
            if (file.getSize() > IncidentImportFile.MAX_BYTES) throw new BusinessRuleException("The file is larger than 1 MB. Split it, for example by season");
            String json = new String(file.getBytes(), StandardCharsets.UTF_8);
            return show(imports.preview(json), json, model);
        } catch (BusinessRuleException refused) {
            return refuse(refused, model);
        }
    }

    @PostMapping("/save")
    public String save(@RequestParam String json, @RequestParam String fingerprint, Model model, RedirectAttributes redirect) {
        // A form turns every line break of the JSON into two characters.
        String sent = json.replace("\r\n", "\n");
        try {
            var result = imports.store(sent, fingerprint);
            if (!result.stored()) {
                model.addAttribute("errorMessage", "Nothing was imported, because the league data changed since the preview. Check it again.");
                return show(result.preview(), sent, model);
            }
            var preview = result.preview();
            redirect.addFlashAttribute("successMessage", "Imported: " + preview.added() + " new, " + preview.updated() + " updated, "
                    + preview.unchanged() + " unchanged");
            return "redirect:/admin/import/incidents";
        } catch (BusinessRuleException refused) {
            return refuse(refused, model);
        }
    }

    private static String show(IncidentImportService.Preview preview, String json, Model model) {
        model.addAttribute("preview", preview);
        model.addAttribute("json", json);
        return VIEW;
    }

    private static String refuse(BusinessRuleException refused, Model model) {
        model.addAttribute("errorMessage", refused.getMessage());
        return VIEW;
    }
}
