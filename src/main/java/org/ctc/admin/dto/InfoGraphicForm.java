package org.ctc.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.InfoGraphicContent;

@Getter
@Setter
@NoArgsConstructor
public class InfoGraphicForm {
    private UUID id;

    @NotNull
    private UUID seasonId;

    @NotBlank(message = "The first title line is required.")
    @Size(max = InfoGraphicContent.MAX_TITLE)
    private String titleLine1;

    @Size(max = InfoGraphicContent.MAX_TITLE)
    private String titleLine2;

    @Size(max = InfoGraphicContent.MAX_FOOTER)
    private String footer;

    @NotBlank(message = "Enter at least one bullet.")
    @Size(max = 4300)
    private String bullets;

    private boolean showInStream;
}
