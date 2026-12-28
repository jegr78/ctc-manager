package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.COMMUNITY_LINKS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.model.CommunityLinkValues;
import org.ctc.domain.repository.CommunityLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reports community links that the form would refuse; a backup with one of them cannot be restored. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommunityLinkAuditService {

    private final CommunityLinkRepository links;

    public List<DataAuditFinding> inspect() {
        var findings = new ArrayList<DataAuditFinding>();
        var addresses = new HashSet<String>();
        for (var link : links.findAllByOrderBySortIndexAscIdAsc()) {
            if (!addresses.add(CommunityLinkValues.key(link.getUrl()))) {
                findings.add(finding(link, "Another community link has the same address."));
            }
            if (!CommunityLinkValues.isSortIndex(link.getSortIndex())) findings.add(finding(link, "The position is out of range."));
            try {
                if (!CommunityLinkValues.of(link.getName(), link.getUrl()).equals(new CommunityLinkValues(link.getName(), link.getUrl()))) {
                    findings.add(finding(link, "The name or the address is not in the form the app stores."));
                }
            } catch (CommunityLinkException refused) {
                findings.add(finding(link, refused.getMessage()));
            }
        }
        return findings;
    }

    private static DataAuditFinding finding(CommunityLink link, String problem) {
        return new DataAuditFinding(COMMUNITY_LINKS, AMBIGUOUS, "Community link " + link.getId(),
                problem + " It blocks the restore of a backup.", "Open the link under Community links and save it again, or delete it.");
    }
}
