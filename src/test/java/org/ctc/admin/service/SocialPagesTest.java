package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SocialPagesTest {

	@Test
	void givenTenRowsOrFewer_whenSplit_thenOnePage() {
		// when / then
		assertThat(SocialPages.split(rows(10))).containsExactly(rows(10));
		assertThat(SocialPages.split(List.of())).as("an empty list still renders one page").containsExactly(List.of());
	}

	@Test
	void givenTwelveRows_whenSplit_thenTwoEvenPagesInOrder() {
		// when
		var pages = SocialPages.split(rows(12));

		// then
		assertThat(pages).hasSize(2);
		assertThat(pages.get(0)).containsExactly(1, 2, 3, 4, 5, 6);
		assertThat(pages.get(1)).containsExactly(7, 8, 9, 10, 11, 12);
	}

	@Test
	void givenTwentyOneRows_whenSplit_thenNoPageExceedsTenRows() {
		// when
		var pages = SocialPages.split(rows(21));

		// then
		assertThat(pages).hasSize(3).allSatisfy(page -> assertThat(page).hasSizeLessThanOrEqualTo(SocialPages.MAX_ROWS));
		assertThat(pages.stream().flatMap(List::stream).toList()).as("every row once, in order").isEqualTo(rows(21));
	}

	private static List<Integer> rows(int count) {
		return IntStream.rangeClosed(1, count).boxed().toList();
	}
}
