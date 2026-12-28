package org.ctc.admin.service;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/** Contract for graphic services that support custom HTML templates. */
public interface TemplateManageable {
	String loadTemplate() throws IOException;

	void saveTemplate(String content) throws IOException;

	void resetTemplate() throws IOException;

	boolean hasCustomTemplate();

	/** The variables that show the seeds of a bracket, which a template saved earlier may lack. */
	default List<String> seedVariables() {
		return List.of();
	}

	/** The {@link #seedVariables} that no expression of the custom template reads; empty for the default template. */
	default List<String> missingSeedVariables() throws IOException {
		if (!hasCustomTemplate()) return List.of();
		var template = loadTemplate();
		return seedVariables().stream().filter(name -> !Pattern.compile("\\$\\{[^}]*\\b" + name + "\\b").matcher(template).find()).toList();
	}

	/** The file below the uploads root that holds the custom template, which the backup includes. */
	String customTemplateFile();
}
