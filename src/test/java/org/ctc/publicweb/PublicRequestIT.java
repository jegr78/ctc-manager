package org.ctc.publicweb;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.Closeable;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

/** Speaks HTTP over sockets, because only the real server parses bodies and keeps threads for slow clients. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:publicrequests;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false",
        "server.forward-headers-strategy=framework", "server.tomcat.threads.max=" + PublicRequestIT.THREADS,
        "server.tomcat.threads.min-spare=1",
        "spring.security.user.name=test-admin", "spring.security.user.password=test-password"})
@ActiveProfiles("prod")
@Tag("integration")
class PublicRequestIT {

    static final int THREADS = 4;
    private static final String MULTIPART = "Content-Type: multipart/form-data; boundary=x\r\n";
    private static final String CHUNKED = "Transfer-Encoding: chunked\r\n";
    private static final String TOKEN = "A".repeat(43);

    @LocalServerPort int port;

    @ParameterizedTest
    @ValueSource(strings = {"GET /live/live.css", "GET /%6Cive/live.css", "GET //live/live.css", "GET /live;x=1/live.css", "GET /live/unknown/path",
            "HEAD /live/live.css", "POST /live/x", "PUT /%6Cive/x", "OPTIONS /live/x", "GET /live"})
    void givenRequestWithABody_whenItReachesTheLivePage_thenItIsRefusedByItsHeadersAlone(String request) throws IOException {
        for (String body : List.of(MULTIPART + "Content-Length: 90000000\r\n", MULTIPART + CHUNKED, "Content-Length: 1\r\n",
                "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: 90000000\r\n", "Content-Length: 5\r\n" + CHUNKED, "Expect: 100-continue\r\nContent-Length: 9\r\n")) {
            // when
            try (var connection = send(request, body)) {
                String answer = connection.answer();

                // then
                assertThat(answer).as("%s with %s", request, body).startsWith("HTTP/1.1 413 ").contains("Connection: close")
                        .doesNotContain("CTC Admin", "/admin", "Set-Cookie");
                assertThat(connection.isClosed()).as("the server ends the connection").isTrue();
            }
        }
    }

    @Test
    void givenMoreSlowBodiesThanThreads_whenTheyAreRefused_thenEveryThreadIsFreeAgain() throws IOException {
        // given
        var slow = new ArrayList<Connection>();
        try {
            for (int i = 0; i < 3 * THREADS; i++) {
                String request = List.of("GET /live/live.css", "POST /live/x", "GET /live/%6Cive").get(i % 3);
                var connection = send(request, MULTIPART + (i % 2 == 0 ? "Content-Length: 3000000\r\n" : CHUNKED + "Connection: close\r\n"));
                slow.add(connection);
                connection.answer();
            }

            // when / then
            for (int i = 0; i < 2 * THREADS; i++) {
                try (var next = send("GET /live/live.css", "")) {
                    assertThat(next.answer()).startsWith("HTTP/1.1 200 ");
                }
            }
        } finally {
            for (var connection : slow) connection.close();
        }
    }

    @Test
    void givenRequestsWithoutABody_whenTheyReachTheLivePage_thenNothingChanges() throws IOException {
        for (String headers : List.of("", "Content-Length: 0\r\n", MULTIPART)) {
            // when / then
            try (var connection = send("GET /live/live.css", headers)) {
                assertThat(connection.answer()).as(headers).startsWith("HTTP/1.1 200 ");
            }
            try (var connection = send("GET /live/" + TOKEN, headers)) {
                assertThat(connection.answer()).as(headers).startsWith("HTTP/1.1 404 ");
            }
        }
    }

    @Test
    void givenTraceWithASlowBody_whenItReachesTheLivePage_thenItIsRefusedAndTheConnectionEnds() throws IOException {
        // when
        try (var connection = send("TRACE /live/live.css", "Content-Length: 9\r\n")) {
            String answer = connection.answer();

            // then
            assertThat(answer).matches("(?s)HTTP/1\\.1 4\\d\\d .*").doesNotContain("CTC Admin", "/admin", "Exception");
            assertThat(connection.isClosed()).isTrue();
        }
    }

    @Test
    void givenHttp10RequestWithABody_whenItReachesTheLivePage_thenItIsRefusedAndTheConnectionEnds() throws IOException {
        // when
        try (var connection = open("GET /live/live.css HTTP/1.0\r\nContent-Length: 9\r\n\r\n")) {
            String answer = connection.answer();

            // then
            assertThat(answer).startsWith("HTTP/1.1 413 ");
            assertThat(connection.isClosed()).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /live/x", "GET /live/live.css", "GET /%6Cive/live.css"})
    void givenSecondRequestInsideARefusedBody_whenItIsSent_thenOnlyOneAnswerComes(String request) throws IOException {
        // given
        String second = "GET /live/live.css HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n";
        String chunk = Integer.toHexString(second.length()) + "\r\n" + second + "\r\n0\r\n\r\n" + second;
        for (String rest : List.of("Content-Length: " + second.length() + "\r\n\r\n" + second, "Content-Length: 1\r\n\r\nx" + second, CHUNKED + "\r\n" + chunk)) {
            // when
            try (var connection = open(request + " HTTP/1.1\r\nHost: 127.0.0.1\r\n" + rest)) {
                String answers = connection.everything();

                // then
                assertThat(answers).as(rest).startsWith("HTTP/1.1 413 ").containsOnlyOnce("HTTP/1.1 ");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /admin/teams/save", "POST /racecast/v1/live", "POST /%72acecast/v1/live", "POST /livery"})
    void givenBodyForAnotherPartOfTheApplication_whenItIsSent_thenTheValveLeavesItAlone(String request) throws IOException {
        // when
        try (var connection = open(request + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}")) {
            // then
            assertThat(connection.answer()).matches("(?s)HTTP/1\\.1 40[13] .*");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/a%20b", "/a;b", "/a//b", "/admin%20x", "/live", "/%2e%2e"})
    void givenForwardedPrefixFromTheClient_whenALiveRequestIsRefused_thenTheServerIgnoresThePrefix(String prefix) throws IOException {
        for (String request : List.of("GET /live/unknown/path", "GET /%6Cive/unknown/path", "GET /live/" + TOKEN + "/state.json", "GET /live/a;b",
                "POST /live/x", "GET /live")) {
            // when
            try (var connection = send(request, "X-Forwarded-Prefix: " + prefix + "\r\n")) {
                String answer = connection.answer();

                // then
                assertThat(answer).as("%s with %s", request, prefix).matches("(?s)HTTP/1\\.1 4\\d\\d .*")
                        .doesNotContain("CTC Admin", "/admin", "Exception", "Set-Cookie", "<nav");
            }
        }
    }

    @Test
    void givenForwardedPrefix_whenTheLoginIsMissing_thenTheAdminIgnoresIt() throws IOException {
        // when / then
        try (var connection = send("GET /admin/seasons", "X-Forwarded-Prefix: /elsewhere\r\n")) {
            assertThat(connection.answer()).startsWith("HTTP/1.1 401 ").doesNotContain("/elsewhere");
        }
    }

    @Test
    void givenAnswersOfTheServerItself_whenALiveRequestIsRefused_thenTheyForbidSniffingAndStoring() throws IOException {
        // when / then
        try (var connection = send("GET /live/live.css", "Content-Length: 1\r\n")) {
            assertThat(connection.answer()).contains("X-Content-Type-Options: nosniff", "Cache-Control: no-store");
        }
    }

    private Connection send(String request, String headers) throws IOException {
        return open(request + " HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html,*/*;q=0.8\r\n" + headers + "\r\n");
    }

    private Connection open(String text) throws IOException {
        var connection = new Connection(new Socket("127.0.0.1", port));
        connection.send(text);
        return connection;
    }

    private record Connection(Socket socket) implements Closeable {

        void send(String text) throws IOException {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(text.getBytes(UTF_8));
            socket.getOutputStream().flush();
        }

        /** Reads one answer; fails when none comes within five seconds. */
        String answer() throws IOException {
            var answer = new StringBuilder();
            byte[] buffer = new byte[65_536];
            int read;
            while (!complete(answer.toString()) && (read = socket.getInputStream().read(buffer)) > 0) {
                answer.append(new String(buffer, 0, read, UTF_8));
            }
            return answer.toString();
        }

        /** Reads until the server ends the connection. */
        String everything() throws IOException {
            var answers = new StringBuilder();
            byte[] buffer = new byte[65_536];
            try {
                int read;
                while ((read = socket.getInputStream().read(buffer)) > 0) answers.append(new String(buffer, 0, read, UTF_8));
            } catch (SocketException reset) {
                // The server ends the connection without reading the rest.
            }
            return answers.toString();
        }

        boolean isClosed() {
            try {
                return socket.getInputStream().read() < 0;
            } catch (IOException reset) {
                return !(reset instanceof SocketTimeoutException);
            }
        }

        private static boolean complete(String answer) {
            int end = answer.indexOf("\r\n\r\n");
            if (end < 0) return false;
            String headers = answer.substring(0, end).toLowerCase(Locale.ROOT);
            if (headers.contains("transfer-encoding: chunked")) return answer.endsWith("0\r\n\r\n");
            return headers.lines().filter(line -> line.startsWith("content-length:"))
                    .allMatch(line -> answer.length() >= end + 4 + Integer.parseInt(line.substring(15).strip()));
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
