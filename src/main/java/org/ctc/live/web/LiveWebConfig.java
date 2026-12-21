package org.ctc.live.web;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class LiveWebConfig implements WebMvcConfigurer {

    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.addFirst(new LiveErrorResolver());
    }

    /** Funnel publishes only {@code /live}, so the page's font is served below it too. */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/live/fonts/**").addResourceLocations("classpath:/static/site/fonts/");
    }

    @Bean
    LiveErrorViewResolver liveErrorViewResolver() {
        return new LiveErrorViewResolver();
    }

    /** The firewall's rejection answers bare on the live path; elsewhere it keeps the default 400. */
    @Bean
    RequestRejectedHandler requestRejectedHandler() {
        var fallback = new HttpStatusRequestRejectedHandler();
        return (request, response, rejected) -> {
            if (LiveBareResponse.isLive(request)) LiveBareResponse.write(response, HttpServletResponse.SC_BAD_REQUEST);
            else fallback.handle(request, response, rejected);
        };
    }

    /** Ahead of the security filters, so refused requests cost no further work. */
    @Bean
    FilterRegistrationBean<LiveRequestLimiter> liveRequestLimiter(Clock clock,
            @Value("${ctc.live.trusted-proxies:127.0.0.1/32,::1/128}") List<String> trustedProxies) {
        var registration = new FilterRegistrationBean<>(new LiveRequestLimiter(clock, trustedProxies));
        registration.addUrlPatterns("/live/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }
}
