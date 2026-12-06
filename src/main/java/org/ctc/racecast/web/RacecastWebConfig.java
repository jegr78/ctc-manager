package org.ctc.racecast.web;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.ForwardedHeaderFilter;

@Configuration
public class RacecastWebConfig {

    /** Proxy headers shape only the absolute result link; admin redirects keep their relative locations. */
    @Bean
    FilterRegistrationBean<ForwardedHeaderFilter> racecastForwardedHeaderFilter() {
        var registration = new FilterRegistrationBean<>(new ForwardedHeaderFilter());
        registration.addUrlPatterns("/racecast/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
