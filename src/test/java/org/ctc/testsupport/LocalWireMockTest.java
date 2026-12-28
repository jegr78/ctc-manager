package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class LocalWireMockTest {

	@RegisterExtension
	static WireMockExtension server = LocalWireMock.server();

	@Test
	void whenServerRuns_thenOnlyTheLoopbackAddressAnswers() throws IOException {
		// given
		var others = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
				.filter(address -> !address.getHostAddress().equals("127.0.0.1")).toList();

		// then
		assertThat(accepts(InetAddress.getByName("127.0.0.1"))).as("127.0.0.1").isTrue();
		assertThat(others).as("other addresses of this machine").isNotEmpty();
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

	private static boolean accepts(InetAddress address) {
		try (var socket = new Socket()) {
			socket.connect(new InetSocketAddress(address, server.getPort()), 1000);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
