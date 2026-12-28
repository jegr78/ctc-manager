package org.ctc.admin.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.model.WebAddress;

/** A link in the admin list; the focus stays on a move button of the link that was just moved. */
public record CommunityLinkRow(UUID id, String name, String url, boolean published, int position, boolean first, boolean last, boolean focusUp, boolean focusDown) {

    /** {@code movedId} is null unless a link was just moved. */
    public static List<CommunityLinkRow> of(List<CommunityLink> links, UUID movedId, boolean movedUp) {
        var rows = new ArrayList<CommunityLinkRow>();
        for (int i = 0; i < links.size(); i++) {
            var link = links.get(i);
            boolean first = i == 0;
            boolean last = i == links.size() - 1;
            boolean moved = link.getId().equals(movedId);
            boolean focusUp = moved && (movedUp && !first || last);
            rows.add(new CommunityLinkRow(link.getId(), link.getName(), link.getUrl(), WebAddress.parse(link.getUrl(), WebAddress.HTTP_OR_HTTPS).isPresent(), i + 1, first, last, focusUp, moved && !focusUp));
        }
        return rows;
    }
}
