package org.ctc.signup.web;

import jakarta.servlet.Filter;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.ctc.sitegen.SiteProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** The filters of the signup requests run ahead of the security filters: origin, size, then the number of requests. */
@Configuration
@RequiredArgsConstructor
public class SignupWebConfig implements WebMvcConfigurer {

    private static final int FIRST = Ordered.HIGHEST_PRECEDENCE + 1;
    private static final String TRUSTED_PROXIES = "${ctc.live.trusted-proxies}";

    private final Clock clock;

    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.addFirst(new SignupErrorResolver(new SignupFailureLog(clock)));
    }

    /** First, because the page can read a refusal of the later filters only with this permission. */
    @Bean
    FilterRegistrationBean<CorsFilter> signupCorsFilter(SiteProperties site) {
        var origins = websiteOrigin(site.publicRoot());
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(SignupController.STATE, permission(origins, "GET"));
        source.registerCorsConfiguration(SignupController.SIGNUP, permission(origins, "POST"));
        return registration(new CorsFilter(source), FIRST);
    }

    @Bean
    FilterRegistrationBean<SignupRequestSizeFilter> signupRequestSizeFilter() {
        return registration(new SignupRequestSizeFilter(), FIRST + 1);
    }

    @Bean
    FilterRegistrationBean<SignupPostLimiter> signupPostLimiter(@Value(TRUSTED_PROXIES) List<String> trustedProxies,
                                                                 @Value("${ctc.signup.max-per-hour}") int maxPerHour) {
        return registration(new SignupPostLimiter(clock, trustedProxies, maxPerHour), FIRST + 2);
    }

    @Bean
    FilterRegistrationBean<SignupStateLimiter> signupStateLimiter(@Value(TRUSTED_PROXIES) List<String> trustedProxies) {
        return registration(new SignupStateLimiter(clock, trustedProxies), FIRST + 2);
    }

    private static <F extends Filter> FilterRegistrationBean<F> registration(F filter, int order) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/signup/*");
        registration.setOrder(order);
        return registration;
    }

    private static CorsConfiguration permission(List<String> origins, String method) {
        var permission = new CorsConfiguration();
        permission.setAllowedOrigins(origins);
        permission.setAllowedMethods(List.of(method));
        permission.setExposedHeaders(List.of("Retry-After"));
        permission.setAllowedHeaders(List.of("Content-Type"));
        return permission;
    }

    /** Scheme, host and port of the website, or nothing when no usable address is configured. */
    static List<String> websiteOrigin(String website) {
        if (website == null) return List.of();
        URI address;
        try {
            address = URI.create(website);
        } catch (IllegalArgumentException notAnAddress) {
            return List.of();
        }
        if (address.getScheme() == null || address.getHost() == null) return List.of();
        String origin = address.getScheme() + "://" + address.getHost() + (address.getPort() < 0 ? "" : ":" + address.getPort());
        return List.of(origin.toLowerCase(Locale.ROOT));
    }
}
