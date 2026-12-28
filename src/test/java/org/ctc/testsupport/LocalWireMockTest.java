package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class LocalWireMockTest {

	private static final Pattern OWN_SERVER = Pattern.compile("WireMockExtension\\s*\\.\\s*newInstance|new\\s+WireMockServer\\s*\\(|@WireMockTest|\\bdynamicPort\\s*\\(");

	@RegisterExtension
	static WireMockExtension server = LocalWireMock.server();

	@Test
	void whenServerRuns_thenOnlyTheLoopbackAddressAnswers() throws IOException {
		// given
		var others = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
				.filter(address -> !address.getHostAddress().equals("127.0.0.1")).toList();

		// then
		assertThat(accepts(InetAddress.getByName("127.0.0.1"))).as("127.0.0.1").isTrue();
		assertThat(others).filteredOn(LocalWireMockTest::accepts).as("addresses that answer beside 127.0.0.1").isEmpty();
	}

	@Test
	void givenAnotherLocalListener_whenStartingOnItsPort_thenTheStartFails() throws IOException {
		try (var other = new ServerSocket()) {
			// given
			other.setReuseAddress(true);
			other.bind(new InetSocketAddress("127.0.0.1", 0));
			var clash = new WireMockServer(LocalWireMock.options().port(other.getLocalPort()));

			// when / then
			assertThatThrownBy(clash::start).hasStackTraceContaining("BindException");
		}
	}

	@Test
	void whenReadingAllTestClasses_thenNoneCreatesAServerOfItsOwn() throws IOException {
		try (var files = Files.walk(Path.of("src/test/java"))) {
			// when
			var violations = files.filter(path -> path.toString().endsWith(".java") && !path.getFileName().toString().startsWith("LocalWireMock"))
					.filter(path -> OWN_SERVER.matcher(read(path)).find()).toList();

			// then
			assertThat(violations).as("classes that must use LocalWireMock.server()").isEmpty();
		}
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static boolean accepts(InetAddress address) {
		try (var socket = new Socket()) {
			socket.connect(new InetSocketAddress(address, server.getPort()), 250);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
