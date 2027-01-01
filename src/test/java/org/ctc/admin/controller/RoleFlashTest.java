package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.ctc.discord.service.RoleReport;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

class RoleFlashTest {

    private final RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

    @Test
    void givenEarlierMessages_whenAdding_thenTheyStayInFront() {
        redirect.addFlashAttribute("successMessage", "Saved");
        redirect.addFlashAttribute("warningMessage", "Not approved: X.");

        RoleFlash.add(redirect, new RoleReport(List.of("A has the role", "B has the role"), List.of("C has none")));

        assertThat(redirect.getFlashAttributes().get("successMessage")).isEqualTo("Saved. A has the role. B has the role");
        assertThat(redirect.getFlashAttributes().get("warningMessage")).isEqualTo("Not approved: X. C has none");
    }

    @Test
    void givenEmptyReport_whenAdding_thenNoMessageAppears() {
        RoleFlash.add(redirect, new RoleReport(List.of(), List.of()));

        assertThat(redirect.getFlashAttributes()).isEmpty();
    }
}
