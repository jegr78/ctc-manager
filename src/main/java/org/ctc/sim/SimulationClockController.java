package org.ctc.sim;

import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("sim")
@RequiredArgsConstructor
public class SimulationClockController {

    private final SimulationClock clock;

    @PostMapping("/sim/clock")
    public ResponseEntity<Map<String, String>> set(@RequestBody ClockRequest request) {
        if (request.instant() == null) return ResponseEntity.badRequest().body(Map.of("error", "instant is required"));
        try {
            clock.set(request.instant());
        } catch (IllegalStateException refused) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", refused.getMessage()));
        }
        return ResponseEntity.ok(Map.of("instant", clock.instant().toString()));
    }

    public record ClockRequest(Instant instant) {
    }
}
