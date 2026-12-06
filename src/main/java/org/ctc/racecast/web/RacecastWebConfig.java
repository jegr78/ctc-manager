package org.ctc.racecast.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class RacecastWebConfig implements WebMvcConfigurer {

    private final ObjectMapper json;

    public RacecastWebConfig(ObjectMapper json) {
        this.json = json;
    }

    /** First, so the admin error page never answers racecast. */
    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.addFirst(new RacecastErrorResolver(json));
    }

    /** Proxy headers shape only the absolute result link; admin redirects keep their relative locations. */
    @Bean
    FilterRegistrationBean<ForwardedHeaderFilter> racecastForwardedHeaderFilter() {
        var registration = new FilterRegistrationBean<>(new ForwardedHeaderFilter());
        registration.addUrlPatterns("/racecast/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
