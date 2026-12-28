package org.ctc.live.web;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.ctc.publicweb.BareResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The public live page: anonymous, read-only and without a session, ahead of the admin chain. Every method but GET
 * is denied, so a CSRF token protects nothing here and would only create a session for each rejected request.
 */
@Configuration
@Profile({"prod", "docker"})
public class LiveSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    public SecurityFilterChain liveSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher("/live/**")
                .csrf(csrf -> csrf.ignoringRequestMatchers("/live/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, denied) -> forbidden(response))
                        .accessDeniedHandler((request, response, denied) -> forbidden(response)))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, "/live/**").permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    /** Written directly, because {@code sendError} would dispatch to the admin error page. */
    private static void forbidden(HttpServletResponse response) throws IOException {
        BareResponse.write(response, HttpServletResponse.SC_FORBIDDEN);
    }
}
