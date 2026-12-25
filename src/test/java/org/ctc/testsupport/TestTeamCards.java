package org.ctc.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import org.ctc.admin.service.TeamCardService;
import org.ctc.admin.service.TeamCardService.CardPair;

/** Team cards for graphics under test, without a browser. */
public final class TestTeamCards {

    private static final String PIXEL = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    private TestTeamCards() {}

    public static TeamCardService stub() {
        var cards = mock(TeamCardService.class);
        try {
            when(cards.cardsBefore(any(), any(), any())).thenReturn(new CardPair(PIXEL, PIXEL));
            when(cards.cardsAfter(any(), any(), any())).thenReturn(new CardPair(PIXEL, PIXEL));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return cards;
    }
}
