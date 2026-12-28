package org.ctc.publicweb;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;

@Configuration
public class PublicWebConfig {

    @Bean
    WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> publicRequestValve() {
        return server -> server.addEngineValves(new PublicRequestValve());
    }

    @Bean
    PublicErrorViewResolver publicErrorViewResolver() {
        return new PublicErrorViewResolver();
    }

    /** The firewall's rejection answers bare in the public areas; elsewhere it keeps the default 400. */
    @Bean
    RequestRejectedHandler requestRejectedHandler() {
        var fallback = new HttpStatusRequestRejectedHandler();
        return (request, response, rejected) -> {
            if (PublicArea.any(request)) BareResponse.write(response, HttpServletResponse.SC_BAD_REQUEST);
            else fallback.handle(request, response, rejected);
        };
    }
}
