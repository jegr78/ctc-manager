package org.ctc.admin.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.LiveLinkAdminService;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/live-links/{reference}")
@RequiredArgsConstructor
public class LiveLinkController {

    private final LiveLinkAdminService links;

    @PostMapping("/issue")
    public String issue(@PathVariable String reference, @RequestParam(required = false) UUID raceId,
                        RedirectAttributes redirect) {
        links.issue(reference);
        redirect.addFlashAttribute("successMessage", "Public live link issued. Earlier links no longer open the page.");
        return "redirect:" + links.returnPath(reference, raceId);
    }

    @PostMapping("/revoke")
    public String revoke(@PathVariable String reference, @RequestParam(required = false) UUID raceId,
                         RedirectAttributes redirect) {
        links.revoke(reference);
        redirect.addFlashAttribute("successMessage", "Public live link revoked.");
        return "redirect:" + links.returnPath(reference, raceId);
    }
}
