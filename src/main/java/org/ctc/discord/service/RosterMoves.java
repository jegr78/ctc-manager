package org.ctc.discord.service;

import java.util.ArrayList;
import java.util.List;
import org.ctc.domain.service.RosterMoved;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Collects the committed roster moves of the current web request. Outside a request it keeps nothing. */
@Component
public class RosterMoves {

    private static final String ATTRIBUTE = RosterMoves.class.getName();

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMoved(RosterMoved move) {
        var request = RequestContextHolder.getRequestAttributes();
        if (request == null) return;
        var moves = new ArrayList<>(collected(request));
        moves.add(move);
        request.setAttribute(ATTRIBUTE, moves, RequestAttributes.SCOPE_REQUEST);
    }

    /** The moves since the last call, in order. */
    public List<RosterMoved> drain() {
        var request = RequestContextHolder.getRequestAttributes();
        if (request == null) return List.of();
        var moves = collected(request);
        request.removeAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return moves;
    }

    @SuppressWarnings("unchecked")
    private static List<RosterMoved> collected(RequestAttributes request) {
        var moves = request.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return moves == null ? List.of() : List.copyOf((List<RosterMoved>) moves);
    }
}
