package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.ROSTER_REQUESTS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.RosterRequestValues;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.service.SignupText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reports roster requests that contradict themselves, an invalid Team Manager role and invalid Discord accounts of drivers, by ID and field only. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RosterRequestAuditService {
    private static final String BLOCKS_RESTORE = " A backup with this record cannot be restored.";

    private final RosterRequestRepository requests;
    private final DiscordGlobalConfigRepository discordConfigs;
    private final DriverRepository drivers;

    public List<DataAuditFinding> inspect() {
        var findings = new ArrayList<DataAuditFinding>();
        for (var config : discordConfigs.findAll()) {
            if (config.getTeamManagerRoleId() != null && !SignupText.isDiscordId(config.getTeamManagerRoleId())) {
                findings.add(new DataAuditFinding(ROSTER_REQUESTS, AMBIGUOUS, "Discord settings", "The Team Manager role ID is invalid." + BLOCKS_RESTORE,
                        "Enter the ID of the role in the Discord settings, or leave the field empty"));
            }
        }
        for (var driver : drivers.findAll()) {
            if (driver.getDiscordUserId() == null) continue;
            boolean valid = SignupText.isDiscordId(driver.getDiscordUserId());
            if (valid && !driver.isNotOnDiscord()) continue;
            findings.add(new DataAuditFinding(ROSTER_REQUESTS, AMBIGUOUS, "Driver " + driver.getId(),
                    (valid ? "The driver has a Discord account and is marked as not on Discord." : "The Discord account is invalid.") + BLOCKS_RESTORE,
                    "Clear the account on the driver page and link it again"));
        }
        for (var request : requests.findAll()) {
            var problems = RosterRequestValues.of(request).problems();
            if (!problems.isEmpty()) {
                findings.add(new DataAuditFinding(ROSTER_REQUESTS, AMBIGUOUS, "Roster request " + request.getId(),
                        "The request " + String.join("; it ", problems) + "." + BLOCKS_RESTORE,
                        "The app offers no correction for a stored request; review the row in the database"));
            }
        }
        return findings;
    }
}
