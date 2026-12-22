package org.ctc.gt7sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@CtcDevSpringBootContext
@Tag("integration")
class Gt7CarImageRollbackIT {

    private static final String GT7_ID = "car2147483001";

    @Autowired Gt7SyncService sync;
    @Autowired TrackRepository tracks;
    @Autowired CarRepository cars;
    @MockitoSpyBean FileStorageService storage;
    @MockitoBean Gt7ScraperService scraper;
    @MockitoBean GtPlusCarYearSource years;

    @Test
    void givenDownloadedCarImage_whenALaterTrackUpdateFails_thenTheCarFileIsRemoved() throws Exception {
        // given
        String trackName = "Test_CarRollback_" + UUID.randomUUID();
        UUID trackId = tracks.saveAndFlush(new Track(trackName, "Japan")).getId();
        var stored = new AtomicReference<String>();
        Mockito.when(scraper.scrapeCars()).thenReturn(List.of(
                new Gt7ScraperService.ScrapedCar(GT7_ID, "Test_CarRollback", "Test Car", "https://example.test/car.png")));
        Mockito.when(scraper.scrapeTracks(true)).thenReturn(List.of(
                new Gt7ScraperService.ScrapedTrack("4bf61b", trackName, "Japan", "30cb0b", "https://example.test/track.png")));
        doAnswer(call -> {
            stored.set(storage.storeBytes("cars", call.getArgument(1), "car.png", new byte[] {1}));
            return stored.get();
        }).when(storage).storeFromUrl(eq("cars"), any(), anyString(), anyString());
        doAnswer(call -> "/uploads/tracks/" + "x".repeat(2000)).when(storage).storeFromUrl(eq("tracks"), any(), anyString(), anyString());
        try {
            var preview = sync.fetchAndPreview();

            // when
            assertThatThrownBy(() -> sync.executeSync(List.of(GT7_ID), List.of(), List.of(), preview.previewId(), List.of(trackId)))
                    .as("the oversized track image path fails the update").isInstanceOf(RuntimeException.class);

            // then
            assertThat(cars.findAllByGt7Id(GT7_ID)).as("the car import rolled back").isEmpty();
            assertThat(stored.get()).as("the car image was downloaded").isNotNull();
            assertThat(storage.exists(stored.get())).as("no image without its car").isFalse();
        } finally {
            storage.delete(stored.get());
            cars.findAllByGt7Id(GT7_ID).forEach(cars::delete);
            tracks.deleteById(trackId);
        }
    }
}
