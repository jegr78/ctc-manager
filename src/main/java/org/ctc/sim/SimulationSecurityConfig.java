package org.ctc.sim;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** The stand-in's interaction calls carry no login; only loopback and the stand-in's own address may make them. */
@Configuration
@Profile("sim")
public class SimulationSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    public SecurityFilterChain simulationSecurityFilterChain(HttpSecurity http,
                                                             @Value("${app.sim.standin-host:}") String standinHost)
            throws Exception {
        return http.securityMatcher("/sim/**")
                .csrf(csrf -> csrf.ignoringRequestMatchers("/sim/**"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorize -> authorize.anyRequest().access((authentication, context) ->
                        new AuthorizationDecision(SimulationNetwork.allowedCaller(context.getRequest().getRemoteAddr(),
                                standinHost, SimulationNetwork::resolve))))
                .build();
    }
}
