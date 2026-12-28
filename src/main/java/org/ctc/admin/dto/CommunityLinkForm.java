package org.ctc.admin.dto;

import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.CommunityLink;

/** {@code CommunityLinkValues} checks the fields. */
@Getter
@Setter
@NoArgsConstructor
public class CommunityLinkForm {
    private UUID id;
    private String name;
    private String url;

    public static CommunityLinkForm of(CommunityLink link) {
        var form = new CommunityLinkForm();
        form.id = link.getId();
        form.name = link.getName();
        form.url = link.getUrl();
        return form;
    }
}
