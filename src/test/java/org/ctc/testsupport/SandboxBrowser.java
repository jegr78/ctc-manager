package org.ctc.testsupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** The processes of a running {@code SandboxedHtmlRenderer}; browsers of other tests in this JVM are left out. */
public final class SandboxBrowser {

	private static final String SANDBOX_ARGUMENT = "--proxy-server=http://127.0.0.1:9";

	private SandboxBrowser() {
	}

	public static boolean isRunning() {
		return browsers().anyMatch(ProcessHandle::isAlive);
	}

	/** Whether Chromium has started a process for a page. */
	public static boolean opensPage() {
		return browsers().flatMap(ProcessHandle::descendants).anyMatch(process -> commandLine(process).contains("--type=renderer"));
	}

	/** Playwright's driver, the browser and its children. */
	public static List<ProcessHandle> processes() {
		return browsers().flatMap(browser -> Stream.of(browser.parent().stream(), Stream.of(browser), browser.descendants()).flatMap(each -> each))
				.toList();
	}

	public static void kill() {
		browsers().flatMap(browser -> Stream.concat(Stream.of(browser), browser.descendants())).toList().forEach(ProcessHandle::destroyForcibly);
	}

	private static Stream<ProcessHandle> browsers() {
		return ProcessHandle.current().descendants().filter(process -> commandLine(process).contains(SANDBOX_ARGUMENT));
	}

	/** Chromium's children on Linux join their arguments into one text, in which the JDK finds none. */
	private static String commandLine(ProcessHandle process) {
		try {
			return Files.readString(Path.of("/proc", String.valueOf(process.pid()), "cmdline")).replace('\0', ' ');
		} catch (IOException noProcFileOrEnded) {
			return process.info().commandLine().orElse("");
		}
	}
}
