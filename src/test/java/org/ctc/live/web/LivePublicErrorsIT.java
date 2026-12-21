package org.ctc.live.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:livepublicerrors;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false",
        "server.forward-headers-strategy=framework",
        "spring.security.user.name=test-admin", "spring.security.user.password=test-password"})
@ActiveProfiles("prod")
@Tag("integration")
class LivePublicErrorsIT {

    private static final String TOKEN = "A".repeat(43);

    @LocalServerPort int port;

    private record Answer(int status, String body, List<String> cookies) { }

    /** Sends what a browser sends, so an error dispatch would pick the HTML error page. */
    private Answer send(HttpMethod method, String rawPath) {
        return RestClient.create().method(method).uri(URI.create("http://127.0.0.1:" + port + rawPath))
                .header(HttpHeaders.ACCEPT, "text/html,application/xhtml+xml,*/*;q=0.8")
                .exchange((request, response) -> new Answer(response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes()),
                        response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE)));
    }

    @Test
    void givenNoCredentials_whenPostingToLive_thenBare403WithoutAdminPageOrCookie() {
        // when
        var answer = send(HttpMethod.POST, "/live/" + TOKEN);

        // then
        assertThat(answer.status()).isEqualTo(403);
        assertThat(answer.body()).as("the denial names nothing").doesNotContain("CTC Admin", "/admin");
        assertThat(answer.cookies()).as("a rejected request sets no cookie").isEmpty();
    }

    @Test
    void givenNoCredentials_whenPuttingOrDeletingBelowLive_thenBare403() {
        // when / then
        for (var method : List.of(HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.PATCH)) {
            var answer = send(method, "/live/" + TOKEN + "/state.json");
            assertThat(answer.status()).as("%s is denied", method).isEqualTo(403);
            assertThat(answer.body()).as("%s denial names nothing", method).doesNotContain("CTC Admin", "/admin");
        }
    }

    @Test
    void givenPathTheFirewallRejects_whenRequestingBelowLive_thenBareStatusWithoutAdminPage() {
        // when / then
        for (var path : List.of("/live/a;b", "/live//a", "/live/%2F%2Fa")) {
            var answer = send(HttpMethod.GET, path);
            assertThat(answer.status()).as("%s is rejected", path).isEqualTo(400);
            assertThat(answer.body()).as("%s rejection names nothing", path).doesNotContain("CTC Admin", "/admin/");
            assertThat(answer.cookies()).as("%s sets no cookie", path).isEmpty();
        }
    }

    @Test
    void givenNoCredentials_whenGettingLiveRootOrUnknownToken_thenBare404() {
        // when / then
        for (var path : List.of("/live", "/live/", "/live/" + TOKEN, "/live/" + TOKEN + "/state.json")) {
            var answer = send(HttpMethod.GET, path);
            assertThat(answer.status()).as("%s is not found", path).isEqualTo(404);
            assertThat(answer.body()).as("%s names nothing", path).doesNotContain("CTC Admin", "/admin");
        }
    }

    @Test
    void givenFirewallRejectionOutsideLive_whenRequesting_thenDefaultBehaviourStays() {
        // when
        var answer = send(HttpMethod.GET, "/admin/a;b");

        // then
        assertThat(answer.status()).as("the default firewall answer outside /live").isEqualTo(400);
    }
}
