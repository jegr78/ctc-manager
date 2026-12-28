package org.ctc.signup.web;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Admits exactly the two requests of the public signup page, anonymous and without a session. There is no login behind
 * them, so a CSRF token would protect nothing.
 */
@Configuration
@Profile({"prod", "docker"})
public class SignupSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 2)
    public SecurityFilterChain signupSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher("/signup/**")
                .csrf(csrf -> csrf.ignoringRequestMatchers("/signup/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, denied) -> forbidden(response))
                        .accessDeniedHandler((request, response, denied) -> forbidden(response)))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, SignupController.STATE).permitAll()
                        .requestMatchers(HttpMethod.POST, SignupController.SIGNUP).permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    private static void forbidden(HttpServletResponse response) throws IOException {
        SignupAnswer.write(response, HttpStatus.FORBIDDEN.value(), HttpStatus.FORBIDDEN.getReasonPhrase());
    }
}
