package org.ctc.admin.controller;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseStatus;

/** The page Spring Security forwards a denied request to, keeping the request's HTTP method. */
@Controller
public class AccessDeniedController {

	private static final String PATH = "/admin/access-denied";

	@GetMapping(PATH)
	@ResponseStatus(HttpStatus.FORBIDDEN)
	public String accessDenied(Model model) {
		return page(model, "You do not have permission to access this resource.");
	}

	@RequestMapping(path = PATH, method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE})
	@ResponseStatus(HttpStatus.FORBIDDEN)
	public String submissionDenied(Model model) {
		return page(model, "The form expired or you do not have permission. Go back, reload the page and submit it again.");
	}

	private static String page(Model model, String message) {
		model.addAttribute("status", 403);
		model.addAttribute("error", "Access Denied");
		model.addAttribute("message", message);
		return "admin/access-denied";
	}
}
