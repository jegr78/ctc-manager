package org.ctc.publicweb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.core.AsyncContextImpl;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;
import org.apache.coyote.ActionHook;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** Bodies the application leaves unread, seen from the server. */
class PublicRequestValveTest {

    private final List<ActionCode> actions = new ArrayList<>();
    private final PublicRequestValve valve = new PublicRequestValve(Duration.ofSeconds(5));
    private final org.apache.coyote.Request received = new org.apache.coyote.Request();
    private final Request request = new Request(new Connector(), received);
    private final Response response;
    private boolean async;

    PublicRequestValveTest() {
        var answer = new org.apache.coyote.Response();
        received.setResponse(answer);
        answer.setRequest(received);
        ActionHook server = (code, parameter) -> {
            actions.add(code);
            if (code == ActionCode.ASYNC_IS_ASYNC) ((AtomicBoolean) parameter).set(async);
        };
        ReflectionTestUtils.setField(received, "hook", server);
        ReflectionTestUtils.setField(answer, "hook", server);
        received.method().setString("POST");
        received.requestURI().setString("/signup");
        received.setContentLength(3_000_000);
        response = new Response(answer);
        response.setRequest(request);
    }

    private interface Servlet {
        void invoke(Response response) throws IOException, ServletException;
    }

    private void invoke(Servlet servlet) throws IOException, ServletException {
        valve.setNext(new ValveBase() {
            @Override
            public void invoke(Request request, Response response) throws IOException, ServletException {
                servlet.invoke(response);
            }
        });
        valve.invoke(request, response);
    }

    @Test
    void givenUnreadBody_whenTheAnswerIsWritten_thenItIsSentBeforeTheBodyIsGivenUp() throws Exception {
        // when
        invoke(answer -> answer.setStatus(429));

        // then
        assertThat(actions).containsSubsequence(ActionCode.COMMIT, ActionCode.DISABLE_SWALLOW_INPUT);
        assertThat(received.getResponse().getMimeHeaders().getHeader("Connection")).isEqualTo("close");
    }

    @Test
    void givenUnreadBody_whenTheServletFails_thenNoEmptyAnswerIsSentForIt() {
        for (var failure : List.of(new ServletException("test"), new IllegalStateException("test"))) {
            // when / then
            actions.clear();
            assertThatThrownBy(() -> invoke(answer -> {
                if (failure instanceof ServletException checked) throw checked;
                throw (IllegalStateException) failure;
            })).isSameAs(failure);
            assertThat(actions).contains(ActionCode.DISABLE_SWALLOW_INPUT).doesNotContain(ActionCode.COMMIT);
        }
    }

    @Test
    void givenUnreadBody_whenTheRequestGoesOnAsynchronously_thenItsAnswerStaysOpen() throws Exception {
        // given
        async = true;
        ReflectionTestUtils.setField(request, "asyncContext", new AsyncContextImpl(request));

        // when
        invoke(answer -> { });

        // then
        assertThat(actions).contains(ActionCode.DISABLE_SWALLOW_INPUT).doesNotContain(ActionCode.COMMIT);
    }
}
