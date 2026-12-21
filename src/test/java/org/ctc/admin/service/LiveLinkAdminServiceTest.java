package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.live.LiveShareService;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastReference;
import org.junit.jupiter.api.Test;

class LiveLinkAdminServiceTest {

    private final LiveShareService shares = mock(LiveShareService.class);
    private final RacecastReference reference = RacecastReference.match(UUID.randomUUID());

    @Test
    void givenPublicBaseUrlWithTrailingSlash_whenViewingLink_thenUrlStartsWithTheConfiguredBase() {
        // given
        when(shares.link(reference)).thenReturn(Optional.of("/live/token"));
        var service = service(" https://box.example.ts.net// ");

        // when
        var link = service.forReference(reference.value(), "https://manager.example.test:9443");

        // then
        assertThat(link.url()).as("the configured base wins over the request origin, trailing slashes trimmed")
                .isEqualTo("https://box.example.ts.net/live/token");
        assertThat(link.path()).isEqualTo("/live/token");
    }

    @Test
    void givenNoPublicBaseUrl_whenViewingLink_thenUrlStartsWithTheRequestOrigin() {
        // given
        when(shares.link(reference)).thenReturn(Optional.of("/live/token"));

        // when
        var link = service("").forReference(reference.value(), "https://manager.example.test:9443/");

        // then
        assertThat(link.url()).isEqualTo("https://manager.example.test:9443/live/token");
    }

    @Test
    void givenNoActiveLink_whenViewingLink_thenNoPathAndNoUrl() {
        // given
        when(shares.link(reference)).thenReturn(Optional.empty());

        // when
        var link = service("https://box.example.ts.net").forReference(reference.value(), "https://manager.example.test");

        // then
        assertThat(link.path()).isNull();
        assertThat(link.url()).isNull();
    }

    private LiveLinkAdminService service(String publicBaseUrl) {
        return new LiveLinkAdminService(shares, mock(RacecastEventService.class), mock(RaceRepository.class), publicBaseUrl);
    }
}
