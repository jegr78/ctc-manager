package org.ctc.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.util.Arrays;
import org.ctc.CtcManagerApplication;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;

class ControllerBoundaryTest {

    @Test
    void whenScanningControllers_thenNoneHoldsARepository() {
        // given
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));

        // when
        var controllers = scanner.findCandidateComponents("org.ctc").stream()
                .map(definition -> ClassUtils.resolveClassName(definition.getBeanClassName(), null))
                .filter(type -> location(type).equals(location(CtcManagerApplication.class))).toList();

        // then
        assertThat(controllers).as("scanned controllers").hasSizeGreaterThan(20);
        assertThat(controllers.stream().flatMap(type -> Arrays.stream(type.getDeclaredFields()))
                .filter(field -> Repository.class.isAssignableFrom(field.getType()))
                .map(field -> field.getDeclaringClass().getSimpleName() + "." + field.getName()))
                .as("controllers read and write through services").isEmpty();
    }

    private static URL location(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }
}
