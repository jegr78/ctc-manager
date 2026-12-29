package org.ctc.signup.web;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.Closeable;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;

/** Slow and refused signups on a server with few threads; every signup is refused, because no season is open. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:signuprequests;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false", "ctc.site.public-base-url=https://site.example.test/ctc/",
        "server.forward-headers-strategy=framework", "server.tomcat.threads.max=" + SignupRequestIT.THREADS, "server.tomcat.threads.min-spare=1",
        "ctc.public.body-time-limit=2s", "spring.security.user.name=test-admin", "spring.security.user.password=test-password"})
@ActiveProfiles("prod")
@Tag("integration")
class SignupRequestIT {

    /** More than the 20 bodies the server takes at once. */
    static final int THREADS = 24;
    private static final int MAX_BODIES = 20;
    private static final String MULTIPART = "Content-Type: multipart/form-data; boundary=x\r\n";
    private static final String START = "--x\r\nContent-Disposition: form-data; name=\"signup\"; filename=\"blob\"\r\nContent-Type: application/json\r\n\r\n";
    private static final AtomicInteger CLIENTS = new AtomicInteger();

    @LocalServerPort int port;

    @TestConfiguration
    static class FailingApplication {
        /** Fails behind the limits without reading the body. */
        @Bean
        FilterRegistrationBean<Filter> failingSignupFilter() {
            var registration = new FilterRegistrationBean<Filter>((request, response, chain) -> {
                if (((HttpServletRequest) request).getHeader("X-Test-Failure") != null) throw new ServletException("Test failure");
                chain.doFilter(request, response);
            });
            registration.addUrlPatterns("/signup");
            return registration;
        }
    }

    /** The body is complete, because Spring's error page parses the form and would wait for the rest. */
    @Test
    void givenApplicationThatFailsBeforeReadingTheBody_whenASignupArrives_thenItIsAnsweredAsAFailure() throws IOException {
        // given
        String body = START + "{}\r\n--x--\r\n";

        // when
        try (var connection = send("POST /signup", client() + "X-Test-Failure: yes\r\n" + MULTIPART + "Content-Length: " + body.length() + "\r\n", body)) {
            // then
            assertThat(connection.everything()).startsWith("HTTP/1.1 500 ").containsOnlyOnce("HTTP/1.1 ").doesNotContain("CTC Admin", "Test failure");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET /signup/state", "GET /%73ignup/state", "HEAD /signup/state", "GET /signup", "PUT /signup", "POST /signup/state",
            "POST /signup/other", "POST /%73ignup/other", "TRACE /signup"})
    void givenBodyWhereNoneBelongs_whenItReachesTheSignups_thenItIsRefusedByItsHeadersAlone(String request) throws IOException {
        for (String body : List.of(MULTIPART + "Content-Length: 90000000\r\n", MULTIPART + "Transfer-Encoding: chunked\r\n")) {
            // when
            try (var connection = send(request, body, "")) {
                String answer = connection.everything();

                // then
                assertThat(answer).as("%s with %s", request, body).matches("(?s)HTTP/1\\.1 4(05|13) .*").doesNotContain("CTC Admin", "Set-Cookie");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /signup", "POST /%73ignup"})
    void givenRefusedSignupWithASlowBody_whenItIsAnswered_thenTheServerEndsTheConnectionUnread(String request) throws IOException {
        for (String headers : List.of("Content-Length: 3145729\r\n", "Transfer-Encoding: chunked\r\n", "Origin: https://evil.example\r\nContent-Length: 3000000\r\n")) {
            // when
            try (var connection = send(request, MULTIPART + headers, "")) {
                String answer = connection.everything();

                // then
                assertThat(answer).as(headers).matches("(?s)HTTP/1\\.1 4(03|11|13) .*").containsOnlyOnce("HTTP/1.1 ").contains("\r\nConnection: close\r\n");
            }
        }
    }

    @Test
    void givenClientAboveItsLimit_whenItsNextSlowSignupIsRefused_thenTheConnectionEndsUnread() throws IOException {
        // given
        String client = client();
        String empty = START + "{}\r\n--x--\r\n";
        for (int i = 0; i < 30; i++) {
            try (var connection = send("POST /signup", client + MULTIPART + "Content-Length: " + empty.length() + "\r\n", empty)) {
                assertThat(connection.start()).startsWith("HTTP/1.1 400 ");
            }
        }

        // when
        try (var connection = send("POST /signup", client + MULTIPART + "Content-Length: 3000000\r\n", "")) {
            // then
            assertThat(connection.everything()).startsWith("HTTP/1.1 429 ")
                    .contains("Too many attempts from your connection.", "\r\nConnection: close\r\n");
        }
    }

    @Test
    void givenCompleteSignup_whenItIsAnswered_thenTheEndOfTheConnectionIsAnnounced() throws IOException {
        // given
        String body = START + "{\"name\":\"Test\",\"shortName\":\"T\",\"people\":[{\"role\":\"MANAGER\",\"name\":\"Test\",\"discordName\":\"t\"},"
                + "{\"role\":\"STEWARD\",\"name\":\"Test\"}]}\r\n--x--\r\n";

        // when
        try (var connection = send("POST /signup", client() + MULTIPART + "Content-Length: " + body.length() + "\r\n", body)) {
            // then
            assertThat(connection.everything()).startsWith("HTTP/1.1 409 ").contains("\r\nConnection: close\r\n");
        }
    }

    @Test
    void givenAsManySlowUploadsAsAllowed_whenAnotherComes_thenItIsRefusedAndEverythingElseIsServedUntilTheTimeIsUp() throws Exception {
        // given
        var slow = new ArrayList<Connection>();
        try {
            for (int i = 0; i < MAX_BODIES; i++) slow.add(slowUpload());

            // when
            await().atMost(Duration.ofSeconds(1)).until(() -> {
                // An earlier question may have held a place when an upload came, which then was refused.
                for (int i = 0; i < slow.size(); i++) {
                    if (slow.get(i).isAnswered()) slow.set(i, slowUpload()).close();
                }
                return answerToASignup().startsWith("HTTP/1.1 503 ");
            });

            // then
            try (var state = send("GET /signup/state", "", "")) {
                assertThat(state.start()).startsWith("HTTP/1.1 200 ");
            }
            try (var admin = send("GET /admin/seasons", "", "")) {
                assertThat(admin.start()).startsWith("HTTP/1.1 401 ");
            }

            // when
            long start = System.nanoTime();
            await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() -> {
                for (var connection : slow) connection.trickle();
                return answerToASignup().startsWith("HTTP/1.1 400 ");
            });

            // then
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("bytes that keep coming do not extend the time").isLessThan(Duration.ofSeconds(6));
        } finally {
            for (var connection : slow) connection.close();
        }
    }

    private Connection slowUpload() throws IOException {
        return send("POST /signup", client() + MULTIPART + "Content-Length: 3000000\r\n", START);
    }

    private String answerToASignup() throws IOException {
        String body = START + "{}\r\n--x--\r\n";
        try (var connection = send("POST /signup", client() + MULTIPART + "Content-Length: " + body.length() + "\r\n", body)) {
            return connection.start();
        }
    }

    private static String client() {
        return "X-Forwarded-For: 198.51.100." + CLIENTS.incrementAndGet() + "\r\n";
    }

    private Connection send(String request, String headers, String body) throws IOException {
        var connection = new Connection(new Socket("127.0.0.1", port));
        connection.send(request + " HTTP/1.1\r\nHost: 127.0.0.1\r\n" + headers + "\r\n" + body);
        return connection;
    }

    private record Connection(Socket socket) implements Closeable {

        void send(String text) throws IOException {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(text.getBytes(UTF_8));
            socket.getOutputStream().flush();
        }

        boolean isAnswered() throws IOException {
            return socket.getInputStream().available() > 0;
        }

        void trickle() {
            try {
                socket.getOutputStream().write('a');
            } catch (IOException ended) {
                // The server has given up on this upload.
            }
        }

        /** The first bytes of the next answer. */
        String start() throws IOException {
            byte[] buffer = new byte[65_536];
            int read = socket.getInputStream().read(buffer);
            return read < 0 ? "" : new String(buffer, 0, read, UTF_8);
        }

        /** Reads until the server ends the connection; fails when it keeps it open for five seconds. */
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

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
