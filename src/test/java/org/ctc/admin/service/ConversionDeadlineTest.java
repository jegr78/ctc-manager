package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ConversionDeadlineTest {

	@Test
	void givenWorkThatWaitsForever_whenTheLimitHasPassed_thenEachOfItsWaitsEndsAndTheThreadIsFreeAgain() {
		// given
		var never = new CountDownLatch(1);

		// when
		try (var deadline = ConversionDeadline.after(Duration.ofMillis(50))) {
			assertThat(deadline).isNotNull();
			assertThatThrownBy(() -> waitFor(never)).as("the page").isInstanceOf(InterruptedException.class);
			assertThatThrownBy(() -> waitFor(never)).as("the close after it").isInstanceOf(InterruptedException.class);
		}

		// then
		assertThat(Thread.currentThread().isInterrupted()).isFalse();
	}

	@Test
	void givenWorkWithinTheLimit_whenItIsDone_thenNothingInterruptsTheThreadLater() throws InterruptedException {
		// when
		try (var deadline = ConversionDeadline.after(Duration.ofMillis(100))) {
			assertThat(deadline).isNotNull();
		}

		// then
		assertThat(new CountDownLatch(1).await(300, TimeUnit.MILLISECONDS)).isFalse();
	}

	@Test
	void givenThreadThatSomebodyElseInterrupted_whenTheWorkEndsInTime_thenItStaysInterrupted() {
		// when
		try (var deadline = ConversionDeadline.after(Duration.ofSeconds(30))) {
			assertThat(deadline).isNotNull();
			Thread.currentThread().interrupt();
		}

		// then
		assertThat(Thread.interrupted()).isTrue();
	}

	private static void waitFor(CountDownLatch never) throws InterruptedException {
		assertThat(never.await(5, TimeUnit.SECONDS)).as("ended by itself").isTrue();
	}
}
