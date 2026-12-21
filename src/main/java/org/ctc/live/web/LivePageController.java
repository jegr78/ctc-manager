package org.ctc.live.web;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.ctc.live.LiveShareService;
import org.ctc.live.PublicBoardService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;

/** The public, read-only live page of a pairing, opened by its share token. */
@Controller
@RequiredArgsConstructor
public class LivePageController {

    static final String NOT_FOUND = "Not found";
    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final String TOKEN = "/live/{token:" + LiveShareService.TOKEN_PATTERN + "}";

    private final LiveShareService shares;
    private final PublicBoardService boards;

    /** Without this, an exploded classpath would list the asset directory. */
    @GetMapping({"/live", "/live/"})
    @ResponseBody
    public ResponseEntity<String> root() {
        return notFound();
    }

    @GetMapping(TOKEN)
    public String page(@PathVariable String token, Model model, HttpServletResponse response) {
        var board = shares.resolve(token).flatMap(boards::board);
        if (board.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return "live/not-found";
        }
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Robots-Tag", "noindex");
        model.addAttribute("board", board.get());
        model.addAttribute("token", token);
        model.addAttribute("updatedUtc", utc(board.get().updatedAt()));
        return "live/board";
    }

    @GetMapping(TOKEN + "/state.json")
    @ResponseBody
    public ResponseEntity<?> state(@PathVariable String token) {
        return shares.resolve(token).flatMap(boards::board)
                .<ResponseEntity<?>>map(board -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(MediaType.APPLICATION_JSON).body(board))
                .orElseGet(LivePageController::notFound);
    }

    private static String utc(String instant) {
        if (instant == null) return "–";
        return UTC.format(Instant.parse(instant)) + " UTC";
    }

    static ResponseEntity<String> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.TEXT_PLAIN)
                .cacheControl(CacheControl.noStore()).body(NOT_FOUND);
    }
}
