package org.ctc.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

class ProdSessionCookieConfigTest {

    @Test
    void whenReadingTheProdProfile_thenTheSessionCookieIsSecureHttpOnlyAndSameSiteStrict() {
        // given
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yml"));

        // when
        var properties = yaml.getObject();

        // then
        assertThat(properties).isNotNull();
        assertThat(properties.getProperty("server.servlet.session.cookie.secure")).isEqualTo("true");
        assertThat(properties.getProperty("server.servlet.session.cookie.http-only")).isEqualTo("true");
        assertThat(properties.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("strict");
    }
}
