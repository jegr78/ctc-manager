package org.ctc.testsupport;

import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

/** Creates WireMock servers on a free port of 127.0.0.1. */
public final class LocalWireMock {

	private LocalWireMock() {
	}

	public static WireMockExtension server() {
		return WireMockExtension.newInstance().options(options().dynamicPort()).build();
	}

	/** On macOS a wildcard listener can take a port on which another process already listens at 127.0.0.1, and that process gets the requests. */
	static WireMockConfiguration options() {
		return WireMockConfiguration.options().bindAddress("127.0.0.1");
	}
}
