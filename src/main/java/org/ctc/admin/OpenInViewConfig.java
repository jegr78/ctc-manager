package org.ctc.admin;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Replaces Spring Boot's registration, which cannot leave out a path. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = "spring.jpa.open-in-view", matchIfMissing = true)
public class OpenInViewConfig {

    @Bean
    OpenEntityManagerInViewInterceptor openEntityManagerInViewInterceptor() {
        return new OpenEntityManagerInViewInterceptor();
    }

    /** A signup converts its logo for seconds and must not hold a database connection meanwhile. */
    @Bean
    WebMvcConfigurer openInViewExceptSignups(OpenEntityManagerInViewInterceptor openInView) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addWebRequestInterceptor(openInView).excludePathPatterns("/signup", "/signup/**").order(Ordered.LOWEST_PRECEDENCE);
            }
        };
    }
}
