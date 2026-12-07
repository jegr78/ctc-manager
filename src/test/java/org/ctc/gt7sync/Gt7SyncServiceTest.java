package org.ctc.gt7sync;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.gt7sync.Gt7ScraperService.ScrapedCar;
import org.ctc.gt7sync.Gt7ScraperService.ScrapedTrack;
import org.ctc.gt7sync.Gt7SyncPreview.SyncStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class Gt7SyncServiceTest {

	private static final List<ScrapedCar> SCRAPED_CARS = List.of(
			new ScrapedCar("car102", "Nissan", "Skyline GTS-R (R31) '87", "https://example.com/car102.png"),
			new ScrapedCar("car205", "Toyota", "Sports 800 '65", "https://example.com/car205.png"),
			new ScrapedCar("car310", "Alfa Romeo", "4C Gr.3", "https://example.com/car310.png")
	);
	private static final List<ScrapedTrack> SCRAPED_TRACKS = List.of(
			new ScrapedTrack("0457d4", "Deep Forest Raceway", "Switzerland", "c81494", "https://example.com/track1.png"),
			new ScrapedTrack("12ceac", "Nurburgring Nordschleife", "Germany", "246f6d", "https://example.com/track2.png")
	);
	@Mock
	Gt7ScraperService scraperService;
	@Mock
	CarRepository carRepository;
	@Mock
	TrackRepository trackRepository;
	@Mock
	FileStorageService fileStorageService;
    @Mock GtPlusCarYearSource yearSource;
    @org.mockito.Spy org.ctc.domain.service.CarMetadataService metadataService = new org.ctc.domain.service.CarMetadataService();
    @org.mockito.Spy Gt7SyncPreviewStore previewStore = new Gt7SyncPreviewStore();
	@InjectMocks
	Gt7SyncService syncService;

	@Test
	void givenMixOfNewAndExistingCarsAndTracks_whenFetchAndPreview_thenReturnsCorrectCounts() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);
		when(scraperService.scrapeTracks()).thenReturn(SCRAPED_TRACKS);

		// car102 exists by gt7Id, car205 exists by manufacturer+name, car310 is new
        when(carRepository.findAllByGt7Id("car102")).thenReturn(List.of(existing("car102")));
        when(carRepository.findAllByManufacturerAndName("Toyota", "Sports 800 '65")).thenReturn(List.of(existing("car205")));

		var existingTrack = new Track("Deep Forest Raceway", "Switzerland");
        existingTrack.setId(UUID.randomUUID());
        existingTrack.setImageUrl("/uploads/existing.png");
        when(trackRepository.findByName("Deep Forest Raceway")).thenReturn(java.util.Optional.of(existingTrack));
		when(trackRepository.findByName("Nurburgring Nordschleife")).thenReturn(java.util.Optional.empty());

		// when
		Gt7SyncPreview preview = syncService.fetchAndPreview();

		// then
		assertThat(preview.getNewCarCount()).isEqualTo(1);
		assertThat(preview.getExistingCarCount()).isEqualTo(2);
		assertThat(preview.getNewTrackCount()).isEqualTo(1);
		assertThat(preview.getExistingTrackCount()).isEqualTo(1);

		var alfaEntry = preview.cars().stream()
				.filter(c -> "car310".equals(c.gt7Id())).findFirst().orElseThrow();
		assertThat(alfaEntry.status()).isEqualTo(SyncStatus.NEW);

		var nissanEntry = preview.cars().stream()
				.filter(c -> "car102".equals(c.gt7Id())).findFirst().orElseThrow();
		assertThat(nissanEntry.status()).isEqualTo(SyncStatus.EXISTS);
	}

	@Test
	void givenCarExistsByGt7Id_whenFetchAndPreview_thenGt7IdMatchTakesPriorityOverNameMatch() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);
		when(scraperService.scrapeTracks()).thenReturn(List.of());

		// car102 exists by gt7Id — should not check manufacturer+name
        when(carRepository.findAllByGt7Id("car102")).thenReturn(List.of(existing("car102")));

		// when
		Gt7SyncPreview preview = syncService.fetchAndPreview();

		// then
		var nissanEntry = preview.cars().stream()
				.filter(c -> "car102".equals(c.gt7Id())).findFirst().orElseThrow();
		assertThat(nissanEntry.status()).isEqualTo(SyncStatus.EXISTS);

		// Toyota and Alfa are new
		assertThat(preview.getNewCarCount()).isEqualTo(2);
	}

	@Test
	void givenSelectedCar_whenExecuteSync_thenImportsOnlySelectedCar() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);


		var savedCar = new Car("Alfa Romeo", "4C Gr.3");
		savedCar.setGt7Id("car310");
		var id = UUID.randomUUID();
		savedCar.setId(id);
		when(carRepository.save(any(Car.class))).thenReturn(savedCar);
		when(fileStorageService.storeFromUrl(eq("cars"), eq(id), anyString(), eq("car310.png")))
				.thenReturn("/uploads/cars/" + id + "/car310.png");

		// when
		// Only select car310
		var result = syncService.executeSync(List.of("car310"), List.of());

		// then
		assertThat(result.carsImported()).isEqualTo(1);
		assertThat(result.tracksImported()).isEqualTo(0);
		verify(carRepository, times(2)).save(any(Car.class)); // save + save with imageUrl
	}

	@Test
	void givenSelectedTrack_whenExecuteSync_thenImportsOnlySelectedTrack() throws IOException {
		// given
		when(scraperService.scrapeTracks(true)).thenReturn(SCRAPED_TRACKS);
		when(trackRepository.existsByName(anyString())).thenReturn(false);
		var savedTrack = new Track("Deep Forest Raceway", "Switzerland");
		savedTrack.setId(UUID.randomUUID());
		when(trackRepository.save(any(Track.class))).thenReturn(savedTrack);
		when(fileStorageService.storeFromUrl(eq("tracks"), any(UUID.class), anyString(), anyString()))
				.thenReturn("/uploads/tracks/img.png");

		// when
		var result = syncService.executeSync(List.of(), List.of("Deep Forest Raceway"));

		// then
		assertThat(result.tracksImported()).isEqualTo(1);
		assertThat(result.carsImported()).isEqualTo(0);
		verify(trackRepository, times(2)).save(any(Track.class)); // save + save with imageUrl
	}

	@Test
	void givenAlreadyExistingCar_whenExecuteSync_thenSkipsImport() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);
        when(carRepository.findAllByGt7IdForUpdate("car102")).thenReturn(List.of(existing("car102")));

		// when
		var result = syncService.executeSync(List.of("car102"), List.of());

		// then
		assertThat(result.carsImported()).isEqualTo(0);
		verify(carRepository, never()).save(any(Car.class));
	}

	@Test
	void givenRejectedImageUrl_whenDownloadCarImage_thenBatchCompletesWithoutThrowing() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);
		var savedCar = new Car("Alfa Romeo", "4C Gr.3");
		savedCar.setGt7Id("car310");
		var id = UUID.randomUUID();
		savedCar.setId(id);
		when(carRepository.save(any(Car.class))).thenReturn(savedCar);
		when(fileStorageService.storeFromUrl(eq("cars"), eq(id), anyString(), eq("car310.png")))
				.thenThrow(new IllegalArgumentException("URL host not allowed: example.com"));

		// when
		var result = syncService.executeSync(List.of("car310"), List.of());

		// then
		assertThat(result.carsImported()).as("a rejected image URL does not abort the import").isEqualTo(1);
	}

	@Test
	void givenIoException_whenDownloadCarImage_thenBatchCompletesWithoutThrowing() throws IOException {
		// given
		when(scraperService.scrapeCars()).thenReturn(SCRAPED_CARS);


		var savedCar = new Car("Alfa Romeo", "4C Gr.3");
		savedCar.setGt7Id("car310");
		var id = UUID.randomUUID();
		savedCar.setId(id);
		when(carRepository.save(any(Car.class))).thenReturn(savedCar);

		// storeFromUrl throws IOException — batch must not abort
		when(fileStorageService.storeFromUrl(eq("cars"), eq(id), anyString(), eq("car310.png")))
				.thenThrow(new IOException("download failed"));

		// when
		var result = syncService.executeSync(List.of("car310"), List.of());

		// then — sync completes, car was saved (entity), image download silently failed
		assertThat(result.carsImported()).isEqualTo(1);
		// imageUrl was not set because download failed, but no exception was thrown
		verify(carRepository, atLeastOnce()).save(any(Car.class));
	}
    private Car existing(String id) {
        var source = SCRAPED_CARS.stream().filter(car -> car.gt7Id().equals(id)).findFirst().orElseThrow();
        var car = new Car(source.manufacturer(), source.name());
        car.setId(UUID.randomUUID());
        car.setGt7Id(id);
        return car;
    }


	@Test
	void givenWholeCatalogWithBlockingDownloads_whenExecuteSync_thenDownloadsRunOnABoundedPool() throws Exception {
		// given
		var cars = java.util.stream.IntStream.range(0, 400)
				.mapToObj(i -> new ScrapedCar("car" + i, "Maker", "Car " + i, "https://example.com/car" + i + ".png"))
				.toList();
		when(scraperService.scrapeCars()).thenReturn(cars);
		when(carRepository.save(any(Car.class))).thenAnswer(call -> {
			Car car = call.getArgument(0);
			if (car.getId() == null) car.setId(UUID.randomUUID());
			return car;
		});
		var running = new java.util.concurrent.atomic.AtomicInteger();
		var peak = new java.util.concurrent.atomic.AtomicInteger();
		when(fileStorageService.storeFromUrl(eq("cars"), any(UUID.class), anyString(), anyString())).thenAnswer(call -> {
			peak.accumulateAndGet(running.incrementAndGet(), Math::max);
			try {
				java.util.concurrent.ForkJoinPool.managedBlock(new SleepingBlocker(20));
			} finally {
				running.decrementAndGet();
			}
			return "/uploads/cars/" + call.getArgument(1) + "/" + call.getArgument(3);
		});

		// when
		var result = syncService.executeSync(cars.stream().map(ScrapedCar::gt7Id).toList(), List.of());

		// then
		assertThat(result.errors()).isEmpty();
		assertThat(result.carsImported()).isEqualTo(400);
		assertThat(peak.get()).as("concurrent GT7 image downloads").isLessThanOrEqualTo(Gt7SyncService.IMAGE_DOWNLOADS);
	}

	private static final class SleepingBlocker implements java.util.concurrent.ForkJoinPool.ManagedBlocker {
		private final long millis;
		private boolean done;

		SleepingBlocker(long millis) {
			this.millis = millis;
		}

		@Override
		public boolean block() throws InterruptedException {
			Thread.sleep(millis);
			done = true;
			return true;
		}

		@Override
		public boolean isReleasable() {
			return done;
		}
	}

}
