package org.ctc.racecast.web;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastGraphicFiles;
import org.ctc.racecast.RacecastGraphics;
import org.ctc.racecast.RacecastGraphicsService;
import org.ctc.racecast.RacecastLiveService;
import org.ctc.racecast.RacecastResultService;
import org.ctc.racecast.UnknownReferenceException;
import org.ctc.racecast.api.EventInfo;
import org.ctc.racecast.api.EventList;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.api.ResultStatus;
import org.ctc.racecast.api.WidgetValues;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** The league service endpoints racecast calls; the contract lives in racecast's league-service.openapi.yaml. */
@RestController
@RequestMapping("/racecast/v1")
@RequiredArgsConstructor
public class RacecastController {

    private final RacecastEventService events;
    private final RacecastLiveService live;
    private final RacecastResultService results;
    private final RacecastGraphicFiles graphics;
    private final RacecastGraphicsService broadcastGraphics;

    @GetMapping("/events")
    public EventList events() {
        return events.events();
    }

    @GetMapping("/event")
    public EventInfo event(@RequestParam String ref) {
        var event = events.event(ref).orElseThrow(UnknownReferenceException::new);
        var base = ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
        return event.withRaces(event.races().stream()
                .map(race -> race.overlayUrl() == null ? race : race.withOverlayUrl(base + race.overlayUrl()))
                .map(race -> race.withGraphics(race.graphics().stream()
                        .map(graphic -> new EventInfo.EventGraphic(graphic.name(), base + graphic.url()))
                        .toList()))
                .toList());
    }

    @GetMapping(value = "/graphics/{raceId}/{slug}.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> graphic(@PathVariable UUID raceId, @PathVariable String slug) {
        var file = (slug.startsWith(RacecastGraphicsService.INFO_PREFIX)
                ? broadcastGraphics.infoGraphicFile(raceId, slug.substring(RacecastGraphicsService.INFO_PREFIX.length()))
                : RacecastGraphics.bySlug(slug).flatMap(graphic -> broadcastGraphics.file(raceId, graphic)))
                .orElseThrow(UnknownReferenceException::new);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(new FileSystemResource(file));
    }

    @GetMapping(value = "/overlay/{raceId}.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> overlay(@PathVariable UUID raceId) {
        var file = events.overlay(raceId).orElseThrow(UnknownReferenceException::new);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(new FileSystemResource(file));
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

    @GetMapping(value = "/graphic/{draftId}/{revision:\\d+}.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> graphic(@PathVariable UUID draftId, @PathVariable int revision) {
        var file = graphics.find(draftId, revision).orElseThrow(UnknownReferenceException::new);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(new FileSystemResource(file));
    }

    private static ResultStatus absolute(ResultStatus status) {
        var base = ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
        var linked = status.link() == null ? status : status.withLink(base + status.link());
        return status.graphicUrl() == null ? linked : linked.withGraphicUrl(base + status.graphicUrl());
    }
}
