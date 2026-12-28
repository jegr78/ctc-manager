package org.ctc.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import org.ctc.admin.service.TeamCardService;
import org.ctc.admin.service.TeamCardService.CardPair;

/** Team cards for graphics under test, without a browser. */
public final class TestTeamCards {

    public static final String BEFORE = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
    public static final String AFTER = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    private TestTeamCards() {}

    public static TeamCardService stub() {
        var cards = mock(TeamCardService.class);
        try {
            when(cards.cardsBefore(any())).thenReturn(new CardPair(BEFORE, BEFORE));
            when(cards.cardsAfter(any())).thenReturn(new CardPair(AFTER, AFTER));
            when(cards.cardsAfterMatch(any())).thenReturn(new CardPair(AFTER, AFTER));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return cards;
    }
}
