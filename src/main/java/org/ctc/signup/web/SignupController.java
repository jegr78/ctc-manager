package org.ctc.signup.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.service.TeamSignupService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The two requests of the public signup page. */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SignupController {

    static final String SIGNUP = "/signup";
    static final String STATE = "/signup/state";

    private final TeamSignupService signups;

    record Accepted(String team) { }

    @GetMapping(path = STATE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SignupState> state() {
        var state = signups.openSeason().map(SignupState::open).orElse(SignupState.CLOSED);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(state);
    }

    /** All people travel in the one JSON part, because the server limits the number of parts. */
    @PostMapping(path = SIGNUP, consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Accepted> submit(@RequestPart("signup") SignupForm form,
                                    @RequestPart(name = "logo", required = false) MultipartFile logo,
                                    HttpServletRequest request) throws IOException {
        String team;
        if (form.comesFromABot()) {
            log.info("Ignored a team signup with a filled hidden field");
            team = Objects.requireNonNullElse(form.name(), "");
        } else {
            team = signups.submit(form.toRequest(), logo == null ? null : logo.getBytes()).getName();
        }
        SignupPostLimiter.accept(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Accepted(team));
    }
}
