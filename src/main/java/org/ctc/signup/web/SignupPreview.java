package org.ctc.signup.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.TeamSignupService;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/** Writes the state of the signups into the signup page of a preview, which may not ask for it. */
@Component
@RequiredArgsConstructor
public class SignupPreview {

    private static final String SIGNUP = "<section id=\"signup\"";

    private final TeamSignupService signups;
    private final ObjectMapper mapper;

    /** The page with the state, or unchanged while a restore runs. */
    public Resource withState(Resource page) throws IOException {
        SignupState state;
        try {
            state = SignupState.of(signups.openSeason());
        } catch (BusinessRuleException restoring) {
            return page;
        }
        String shown = page.getContentAsString(StandardCharsets.UTF_8)
                .replace(SIGNUP, SIGNUP + " data-preview-state=\"" + HtmlUtils.htmlEscape(mapper.writeValueAsString(state)) + "\"");
        String name = page.getFilename();
        return new ByteArrayResource(shown.getBytes(StandardCharsets.UTF_8)) {
            @Override public String getFilename() { return name; }
        };
    }
}
