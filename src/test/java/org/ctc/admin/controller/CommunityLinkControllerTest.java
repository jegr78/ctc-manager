package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.ctc.admin.dto.CommunityLinkForm;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.domain.service.CommunityLinkService.Direction;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

class CommunityLinkControllerTest {

    private static final String CONFLICT = "Someone else changed the links at the same moment. Nothing was saved, try again.";

    private final CommunityLinkService service = mock(CommunityLinkService.class);
    private final CommunityLinkController controller = new CommunityLinkController(service);
    private final RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

    @Test
    void givenConcurrentChange_whenSaving_thenTheFormKeepsTheInputAndAsksToTryAgain() {
        // given
        var form = new CommunityLinkForm();
        form.setName("Test");
        var model = new ExtendedModelMap();
        when(service.save(any(), any(), any())).thenThrow(new CannotAcquireLockException("deadlock"));

        // when
        String view = controller.save(form, new BeanPropertyBindingResult(form, "communityLinkForm"), model, redirect);

        // then
        assertThat(view).isEqualTo("admin/community-link-form");
        assertThat(model).containsEntry("errorMessage", CONFLICT).containsEntry("communityLinkForm", form);
    }

    @Test
    void givenConcurrentChange_whenMovingOrDeleting_thenTheListAsksToTryAgain() {
        // given
        when(service.move(any(), any(), anyInt())).thenThrow(new CannotAcquireLockException("deadlock"));
        doThrow(new CannotAcquireLockException("deadlock")).when(service).delete(any());

        // when / then
        assertThat(controller.move(UUID.randomUUID(), Direction.UP, 2, redirect)).isEqualTo("redirect:/admin/community-links");
        assertThat(redirect.getFlashAttributes()).isEqualTo(java.util.Map.of("errorMessage", CONFLICT));
        var second = new RedirectAttributesModelMap();
        assertThat(controller.delete(UUID.randomUUID(), second)).isEqualTo("redirect:/admin/community-links");
        assertThat(second.getFlashAttributes()).isEqualTo(java.util.Map.of("errorMessage", CONFLICT));
    }
}
