package org.ctc.admin.controller;

import java.util.List;
import org.ctc.discord.service.RoleReport;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Adds what happened to Discord roles to the messages of the next page. */
final class RoleFlash {

    private RoleFlash() { }

    static void add(RedirectAttributes redirect, RoleReport report) {
        append(redirect, "successMessage", report.notes());
        append(redirect, "warningMessage", report.warnings());
    }

    private static void append(RedirectAttributes redirect, String name, List<String> sentences) {
        if (sentences.isEmpty()) return;
        String added = String.join(". ", sentences);
        var earlier = redirect.getFlashAttributes().get(name);
        redirect.addFlashAttribute(name, earlier == null ? added : earlier + (earlier.toString().endsWith(".") ? " " : ". ") + added);
    }
}
