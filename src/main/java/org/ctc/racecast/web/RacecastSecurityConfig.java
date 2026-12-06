package org.ctc.racecast.web;

import org.ctc.racecast.RacecastKeyService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * The racecast endpoints authenticate with an issued key, ahead of the admin chain and without its login.
 * Requests carry no cookies, so there is no browser session for a CSRF token to protect.
 */
@Configuration
@Profile({"prod", "docker"})
public class RacecastSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public SecurityFilterChain racecastSecurityFilterChain(HttpSecurity http, RacecastKeyService keys) throws Exception {
        return http.securityMatcher("/racecast/**")
                .csrf(csrf -> csrf.ignoringRequestMatchers("/racecast/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .addFilterBefore(new RacecastKeyFilter(keys), AnonymousAuthenticationFilter.class)
                .build();
    }
}
