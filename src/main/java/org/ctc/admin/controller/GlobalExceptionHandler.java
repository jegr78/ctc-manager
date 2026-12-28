package org.ctc.admin.controller;

import static org.ctc.util.LogSanitizer.sanitize;

import java.util.NoSuchElementException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.exception.ValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@ControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private final Environment environment;

	public GlobalExceptionHandler(Environment environment) {
		this.environment = environment;
	}

	@ExceptionHandler(EntityNotFoundException.class)
	public ModelAndView handleEntityNotFound(EntityNotFoundException ex) {
		log.warn("Entity not found: {}", sanitize(ex.getMessage()));
		return buildErrorView(HttpStatus.NOT_FOUND, "Not Found", ex);
	}

	@ExceptionHandler(NoSuchElementException.class)
	public ModelAndView handleNoSuchElement(NoSuchElementException ex) {
		log.warn("Element not found: {}", sanitize(ex.getMessage()));
		return buildErrorView(HttpStatus.NOT_FOUND, "Not Found", ex);
	}

	@ExceptionHandler(ValidationException.class)
	public ModelAndView handleValidation(ValidationException ex) {
		log.warn("Validation error: {}", sanitize(ex.getMessage()));
		return buildErrorView(HttpStatus.BAD_REQUEST, "Validation Error", ex);
	}

	@ExceptionHandler(BusinessRuleException.class)
	public ModelAndView handleBusinessRule(BusinessRuleException ex) {
		log.warn("Business rule violation: {}", sanitize(ex.getMessage()));
		return buildErrorView(HttpStatus.CONFLICT, "Business Rule Violation", ex);
	}

	@ExceptionHandler(GraphicRenderException.class)
	public ModelAndView handleGraphicNotDrawn(GraphicRenderException ex) {
		log.warn("Graphic not drawn: {}", sanitize(ex.getMessage()));
		return buildErrorView(HttpStatus.SERVICE_UNAVAILABLE, "Graphic not drawn", ex);
	}

	@ExceptionHandler(NoResourceFoundException.class)
	public ModelAndView handleNoResourceFound(NoResourceFoundException ex) {
		log.debug("No static resource: {}", ex.getResourcePath());
		return buildErrorView(HttpStatus.NOT_FOUND, "Not Found", ex);
	}

	@ExceptionHandler(ResponseStatusException.class)
	public ResponseStatusException handleResponseStatus(ResponseStatusException ex) throws ResponseStatusException {
		throw ex;
	}

	@ExceptionHandler(Exception.class)
	public ModelAndView handleGeneral(Exception ex) {
		var clientError = clientError(ex);
		if (clientError != null) {
			log.warn("Rejected request ({}): {}", clientError.value(), sanitize(ex.getMessage()));
			return buildErrorView(clientError, clientError.getReasonPhrase(), ex);
		}
		log.error("Unhandled exception", ex);
		return buildErrorView(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Error", ex);
	}

	/** The 4xx status of a request Spring could not map or bind, null for any other failure. */
	private static HttpStatus clientError(Exception ex) {
		if (ex instanceof ErrorResponse response) {
			var status = HttpStatus.resolve(response.getStatusCode().value());
			return status != null && status.is4xxClientError() ? status : null;
		}
		return ex instanceof MethodArgumentTypeMismatchException || ex instanceof BindException
				|| ex instanceof HttpMessageNotReadableException || isPositionBeyondList(ex) ? HttpStatus.BAD_REQUEST : null;
	}

	/** Any other invalid property is a wrong field name in the application. */
	private static boolean isPositionBeyondList(Exception ex) {
		return ex instanceof InvalidPropertyException && ex.getCause() instanceof IndexOutOfBoundsException;
	}

	private ModelAndView buildErrorView(HttpStatus status, String title, Exception ex) {
		var mav = new ModelAndView("admin/error");
		mav.setStatus(status);
		mav.addObject("status", status.value());
		mav.addObject("error", title);
		mav.addObject("message", ex.getMessage());

		boolean showDetails = environment.matchesProfiles("dev");
		mav.addObject("showDetails", showDetails);
		if (showDetails) {
			mav.addObject("exceptionType", ex.getClass().getSimpleName());
		}

		return mav;
	}
}
