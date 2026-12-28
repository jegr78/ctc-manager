package org.ctc.admin.controller;

import java.util.List;
import java.util.NoSuchElementException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.beans.NotReadablePropertyException;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class GlobalExceptionHandlerTest {

	@Mock
	Environment environment;

	GlobalExceptionHandler handler;

	@BeforeEach
	void setUp() {
		handler = new GlobalExceptionHandler(environment);
	}

	@Test
	void givenEntityNotFound_whenHandled_thenReturns404WithAdminErrorView() {
		// given
		var ex = new EntityNotFoundException("Season", 42L);

		// when
		var mav = handler.handleEntityNotFound(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(404);
		assertThat(mav.getModel().get("error")).isEqualTo("Not Found");
		assertThat(mav.getModel().get("message")).isEqualTo("Season not found with id: 42");
	}

	@Test
	void givenLineBreakInTheMessage_whenHandled_thenTheLogHasOneLinePerRejection(CapturedOutput output) {
		// when
		handler.handleEntityNotFound(new EntityNotFoundException("Season", "1\nforged"));
		handler.handleNoSuchElement(new NoSuchElementException("2\nforged"));
		handler.handleValidation(new ValidationException("3\nforged"));
		handler.handleBusinessRule(new BusinessRuleException("4\nforged"));

		// then
		assertThat(output.getAll()).contains("1_forged", "2_forged", "3_forged", "4_forged").doesNotContain("\nforged");
	}

	@Test
	void givenNoSuchElement_whenHandled_thenReturns404() {
		// given
		var ex = new NoSuchElementException("No value present");

		// when
		var mav = handler.handleNoSuchElement(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(404);
		assertThat(mav.getModel().get("error")).isEqualTo("Not Found");
	}

	@Test
	void givenValidationException_whenHandled_thenReturns400() {
		// given
		var ex = new ValidationException("Name is required");

		// when
		var mav = handler.handleValidation(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(400);
		assertThat(mav.getModel().get("error")).isEqualTo("Validation Error");
		assertThat(mav.getModel().get("message")).isEqualTo("Name is required");
	}

	@Test
	void givenBusinessRuleException_whenHandled_thenReturns409() {
		// given
		var ex = new BusinessRuleException("Cannot delete active season");

		// when
		var mav = handler.handleBusinessRule(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(409);
		assertThat(mav.getModel().get("error")).isEqualTo("Business Rule Violation");
		assertThat(mav.getModel().get("message")).isEqualTo("Cannot delete active season");
	}

	@Test
	void givenGraphicThatWasNotDrawn_whenHandled_thenReturns503WithItsMessage() {
		// when
		var mav = handler.handleGraphicNotDrawn(new GraphicRenderException("Try again.", null));

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel()).containsEntry("error", "Graphic not drawn").containsEntry("message", "Try again.");
	}

	@Test
	void givenUnknownFieldNamedByTheApplication_whenHandled_thenItStaysAFaultWithItsTrace(CapturedOutput output) {
		// when
		var mav = handler.handleGeneral(new NotReadablePropertyException(String.class, "nmae"));

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
		assertThat(output.getAll()).contains("Unhandled exception", "NotReadablePropertyException");
	}

	@Test
	void givenListPositionBeyondEveryList_whenHandled_thenReturns400() {
		// when
		var mav = handler.handleGeneral(new InvalidPropertyException(List.class, "[256]", "Index out of bounds", new IndexOutOfBoundsException(256)));

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
	}

	@Test
	void givenGenericException_whenHandled_thenReturns500() {
		// given
		var ex = new RuntimeException("Something broke");

		// when
		var mav = handler.handleGeneral(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(500);
		assertThat(mav.getModel().get("error")).isEqualTo("Internal Error");
	}

	@Test
	void givenNoResourceFound_whenHandled_thenReturns404() {
		// given
		var ex = new NoResourceFoundException(HttpMethod.GET, "/favicon.ico", "favicon.ico");

		// when
		var mav = handler.handleNoResourceFound(ex);

		// then
		assertThat(mav.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(mav.getViewName()).isEqualTo("admin/error");
		assertThat(mav.getModel().get("status")).isEqualTo(404);
		assertThat(mav.getModel().get("error")).isEqualTo("Not Found");
	}

	@Test
	void givenResponseStatusException_whenHandled_thenRethrown() {
		// given
		var ex = new ResponseStatusException(HttpStatus.CONFLICT, "Duplicate label");

		// when / then
		assertThatThrownBy(() -> handler.handleResponseStatus(ex))
				.isSameAs(ex);
	}

	@Test
	void givenDevProfile_whenException_thenShowDetailsTrue() {
		// given
		when(environment.matchesProfiles("dev")).thenReturn(true);
		var ex = new EntityNotFoundException("Season", 42L);

		// when
		var mav = handler.handleEntityNotFound(ex);

		// then
		assertThat(mav.getModel().get("showDetails")).isEqualTo(true);
		assertThat(mav.getModel().get("exceptionType")).isEqualTo("EntityNotFoundException");
	}

	@Test
	void givenProdProfile_whenException_thenShowDetailsFalse() {
		// given
		when(environment.matchesProfiles("dev")).thenReturn(false);
		var ex = new EntityNotFoundException("Season", 42L);

		// when
		var mav = handler.handleEntityNotFound(ex);

		// then
		assertThat(mav.getModel().get("showDetails")).isEqualTo(false);
		assertThat(mav.getModel()).doesNotContainKey("exceptionType");
	}

	@Test
	void givenRequestSpringRejects_whenHandled_thenKeepsItsClientStatus() {
		// given
		var missing = new MissingServletRequestParameterException("carIds", "List");
		var method = new HttpRequestMethodNotSupportedException("POST");
		var tooLarge = new MaxUploadSizeExceededException(1);
		var binding = new BindException(new Object(), "form");

		// when / then
		assertThat(handler.handleGeneral(missing).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(handler.handleGeneral(method).getStatus()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
		assertThat(handler.handleGeneral(tooLarge).getStatus()).isEqualTo(HttpStatus.valueOf(413));
		assertThat(handler.handleGeneral(binding).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(handler.handleGeneral(missing).getModel().get("error")).isEqualTo("Bad Request");
	}
}
