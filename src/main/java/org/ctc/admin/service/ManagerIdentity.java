package org.ctc.admin.service;

import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Names the manager a permanent correction belongs to. */
@Component
@RequiredArgsConstructor
public class ManagerIdentity {
    private final Environment environment;

    /** Null without a login outside the profiles that run without one. */
    public String of(Principal principal) {
        if (principal != null) return principal.getName();
        return environment.acceptsProfiles(Profiles.of("dev", "local")) ? "development-manager" : null;
    }
}
