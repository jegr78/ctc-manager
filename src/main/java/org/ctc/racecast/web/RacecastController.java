package org.ctc.racecast.web;

import lombok.RequiredArgsConstructor;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastLiveService;
import org.ctc.racecast.RacecastResultService;
import org.ctc.racecast.api.EventInfo;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.api.ResultStatus;
import org.ctc.racecast.api.WidgetValues;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The league service endpoints racecast calls; the contract lives in racecast's league-service.openapi.yaml. */
@RestController
@RequestMapping("/racecast/v1")
@RequiredArgsConstructor
public class RacecastController {

    private final RacecastEventService events;
    private final RacecastLiveService live;
    private final RacecastResultService results;

    @GetMapping("/event")
    public EventInfo event(@RequestParam String ref) {
        return events.event(ref).orElseThrow(UnknownReferenceException::new);
    }

    @PostMapping("/live")
    public WidgetValues live(@RequestBody LiveState state) {
        return live.live(state);
    }

    @PostMapping("/result")
    public ResultStatus result(@RequestBody ResultBody body) {
        return absolute(results.receive(body));
    }

    @GetMapping("/result")
    public ResultStatus resultStatus(@RequestParam String ref, @RequestParam String race) {
        return absolute(results.status(ref, race).orElseThrow(UnknownReferenceException::new));
    }

    private static ResultStatus absolute(ResultStatus status) {
        if (status.link() == null) return status;
        return status.withLink(ServletUriComponentsBuilder.fromCurrentContextPath().toUriString() + status.link());
    }
}
