package org.ctc.dataimport;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Driver;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DriverMatchingServiceTest {

	@Mock
	private DriverRepository driverRepository;

	@Mock
	private PsnAliasRepository aliasRepository;

	@InjectMocks
	private DriverMatchingService matchingService;

	private Driver hills;
	private Driver micky;

	@BeforeEach
	void setUp() {
		hills = new Driver("AHR_Hills_93", "AHR_Hills_93");
		hills.setId(UUID.randomUUID());

		micky = new Driver("miggldeehiggins", "Micky D Higgins");
		micky.setId(UUID.randomUUID());
	}

	@Nested
	class ExactMatchTest {

		@Test
		void givenKnownPsnId_whenFindDriver_thenReturnsExactMatch() {
			// given
			when(driverRepository.findByPsnId("AHR_Hills_93")).thenReturn(Optional.of(hills));

			// when
			var result = matchingService.findDriver("AHR_Hills_93");

			// then
			assertEquals(DriverMatchingService.MatchType.EXACT, result.type());
			assertEquals(hills, result.driver());
			assertFalse(result.needsConfirmation());
		}

		@Test
		void givenPsnIdWithDifferentCase_whenFindDriver_thenReturnsExactMatch() {
			// given
			when(driverRepository.findByPsnId("ahr_hills_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("ahr_hills_93")).thenReturn(Optional.of(hills));

			// when
			var result = matchingService.findDriver("ahr_hills_93");

			// then
			assertEquals(DriverMatchingService.MatchType.EXACT, result.type());
			assertEquals(hills, result.driver());
		}
	}

	@Nested
	class AliasMatchTest {

		@Test
		void givenKnownAlias_whenFindDriver_thenReturnsExactMatch() {
			// given
			when(driverRepository.findByPsnId("OldPsnId_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("OldPsnId_93")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("OldPsnId_93")).thenReturn(Optional.of(hills));

			// when
			var result = matchingService.findDriver("OldPsnId_93");

			// then
			assertEquals(DriverMatchingService.MatchType.EXACT, result.type());
			assertEquals(hills, result.driver());
			assertFalse(result.needsConfirmation());
		}

		@Test
		void givenAliasDifferentCase_whenFindDriver_thenReturnsExactMatch() {
			// given
			when(driverRepository.findByPsnId("oldpsnid_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("oldpsnid_93")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("oldpsnid_93")).thenReturn(Optional.of(hills));

			// when
			var result = matchingService.findDriver("oldpsnid_93");

			// then
			assertEquals(DriverMatchingService.MatchType.EXACT, result.type());
			assertEquals(hills, result.driver());
		}

		@Test
		void givenNoAliasMatch_whenFindDriver_thenFallsToFuzzy() {
			// given
			when(driverRepository.findByPsnId("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("AHR_Hils_93");

			// then
			assertEquals(DriverMatchingService.MatchType.FUZZY, result.type());
			assertEquals(hills, result.driver());
		}

		@Test
		void givenFuzzyMatchOnAlias_whenFindDriver_thenReturnsFuzzyMatch() {
			// given
			hills.addAlias("AHR_Mountain_93");
			when(driverRepository.findByPsnId("AHR_Mountan_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("AHR_Mountan_93")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("AHR_Mountan_93")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("AHR_Mountan_93");

			// then
			assertEquals(DriverMatchingService.MatchType.FUZZY, result.type());
			assertEquals(hills, result.driver());
			assertTrue(result.similarity() >= 0.8);
		}
	}

	@Nested
	class FuzzyMatchTest {

		@Test
		void givenSlightlyMisspelledPsnId_whenFindDriver_thenReturnsFuzzyMatchOnPsnId() {
			// given
			when(driverRepository.findByPsnId("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("AHR_Hils_93")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("AHR_Hils_93");

			// then
			assertEquals(DriverMatchingService.MatchType.FUZZY, result.type());
			assertEquals(hills, result.driver());
			assertTrue(result.needsConfirmation());
			assertTrue(result.similarity() >= 0.8);
		}

		@Test
		void givenSlightlyMisspelledNickname_whenFindDriver_thenReturnsFuzzyMatchOnNickname() {
			// given
			when(driverRepository.findByPsnId("Micky D Higins")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("Micky D Higins")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("Micky D Higins")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("Micky D Higins");

			// then
			assertEquals(DriverMatchingService.MatchType.FUZZY, result.type());
			assertEquals(micky, result.driver());
			assertTrue(result.similarity() >= 0.8);
		}

		@Test
		void givenPsnIdBelowSimilarityThreshold_whenFindDriver_thenReturnsNoMatch() {
			// given
			when(driverRepository.findByPsnId("completely_different")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("completely_different")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("completely_different")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("completely_different");

			// then
			assertEquals(DriverMatchingService.MatchType.NONE, result.type());
			assertNull(result.driver());
		}
	}

	@Nested
	class NoMatchTest {

		@Test
		void givenUnknownPsnId_whenFindDriver_thenReturnsNoMatch() {
			// given
			when(driverRepository.findByPsnId("unknown_driver")).thenReturn(Optional.empty());
			when(driverRepository.findByPsnIdIgnoreCase("unknown_driver")).thenReturn(Optional.empty());
			when(driverRepository.findByAliasIgnoreCase("unknown_driver")).thenReturn(Optional.empty());
			when(driverRepository.findAllWithAliases()).thenReturn(List.of(hills, micky));

			// when
			var result = matchingService.findDriver("unknown_driver");

			// then
			assertEquals(DriverMatchingService.MatchType.NONE, result.type());
			assertFalse(result.isMatch());
		}

		@Test
		void givenBlankInput_whenFindDriver_thenReturnsNoMatch() {
			// when
			var result = matchingService.findDriver("");

			// then
			assertEquals(DriverMatchingService.MatchType.NONE, result.type());
		}

		@Test
		void givenNullInput_whenFindDriver_thenReturnsNoMatch() {
			// when
			var result = matchingService.findDriver(null);

			// then
			assertEquals(DriverMatchingService.MatchType.NONE, result.type());
		}
	}

	@Nested
	class SimilarityTest {

		@Test
		void givenIdenticalStrings_whenCalculateSimilarity_thenReturnsOne() {
			// when / then
			assertEquals(1.0, matchingService.calculateSimilarity("abc", "abc"));
		}

		@Test
		void givenSingleCharDifference_whenCalculateSimilarity_thenReturnsHighSimilarity() {
			// when
			double sim = matchingService.calculateSimilarity("AHR_Hills_93", "AHR_Hils_93");

			// then
			assertTrue(sim > 0.9, "Expected > 0.9 but was " + sim);
		}

		@Test
		void givenDifferentCases_whenCalculateSimilarity_thenIsCaseInsensitive() {
			// when / then
			assertEquals(
					matchingService.calculateSimilarity("ABC", "abc"),
					matchingService.calculateSimilarity("abc", "abc"));
		}

		@Test
		void givenCompletelyDifferentStrings_whenCalculateSimilarity_thenReturnsLowSimilarity() {
			// when
			double sim = matchingService.calculateSimilarity("aaaa", "zzzz");

			// then
			assertTrue(sim < 0.5);
		}
	}

	@Nested
	class ExactBatchTest {

		@Test
		void givenManyNames_whenFindExactDrivers_thenThreeQueriesAnswerAllOfThem() {
			// given
			var names = new java.util.ArrayList<String>();
			for (int i = 0; i < 64; i++) names.add("Name_" + i);
			names.add("AHR_Hills_93");

			// when
			matchingService.findExactDrivers(names);

			// then
			org.mockito.Mockito.verify(driverRepository, org.mockito.Mockito.times(1)).findByPsnIdIn(org.mockito.ArgumentMatchers.anyCollection());
			org.mockito.Mockito.verify(driverRepository, org.mockito.Mockito.times(1)).findByLowerPsnIdIn(org.mockito.ArgumentMatchers.anyCollection());
			org.mockito.Mockito.verify(aliasRepository, org.mockito.Mockito.times(1)).findByLowerAliasIn(org.mockito.ArgumentMatchers.anyCollection());
			org.mockito.Mockito.verifyNoMoreInteractions(driverRepository, aliasRepository);
		}

		@Test
		void givenExactCaseInsensitiveAliasAndAmbiguousNames_whenFindExactDrivers_thenTheSameOrderAsOneByOne() {
			// given
			var twin = new Driver("MIGGLDEEHIGGINS", "Twin");
			twin.setId(UUID.randomUUID());
			var other = new Driver("Other_Driver", "Other");
			other.setId(UUID.randomUUID());
			when(driverRepository.findByPsnIdIn(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(hills));
			when(driverRepository.findByLowerPsnIdIn(org.mockito.ArgumentMatchers.anyCollection()))
					.thenReturn(List.of(hills, micky, twin, other));
			when(aliasRepository.findByLowerAliasIn(org.mockito.ArgumentMatchers.anyCollection()))
					.thenReturn(List.of(new org.ctc.domain.model.PsnAlias(micky, "Micky_Old"), new org.ctc.domain.model.PsnAlias(hills, "other_driver")));

			// when
			var found = matchingService.findExactDrivers(List.of("AHR_Hills_93", "ahr_hills_93", "micky_old",
					"Miggldeehiggins", "other_driver", "Nobody", " "));

			// then
			assertEquals(hills, found.get("AHR_Hills_93"), "an exact PSN ID");
			assertEquals(hills, found.get("ahr_hills_93"), "a PSN ID in another case");
			assertEquals(micky, found.get("micky_old"), "an alias in another case");
			assertEquals(other, found.get("other_driver"), "a PSN ID wins over another driver's alias");
			assertFalse(found.containsKey("Miggldeehiggins"), "two PSN IDs that differ only in case are no match");
			assertFalse(found.containsKey("Nobody"), "an unknown name has no driver");
			assertFalse(found.containsKey(" "), "a blank name has no driver");
		}
	}
}
