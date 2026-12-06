package org.ctc.discord.dto;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** An empty string or a webhook URL on discord.com, or on a host listed in {@code app.discord.allowed-hosts}. */
@Constraint(validatedBy = DiscordWebhookUrlValidator.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface DiscordWebhookUrl {
    String message() default "Must be an empty string or a discord.com webhook URL";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
