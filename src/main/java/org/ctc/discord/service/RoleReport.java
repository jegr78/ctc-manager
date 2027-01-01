package org.ctc.discord.service;

import java.util.List;

/** What happened to Discord roles, in sentences for the admin. A warning asks for a step of the admin. */
public record RoleReport(List<String> notes, List<String> warnings) {
    public RoleReport {
        notes = List.copyOf(notes);
        warnings = List.copyOf(warnings);
    }
}
