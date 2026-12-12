package org.ctc.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/** A text slide of a season (Quick Facts, cheat sheets); {@code slug} is fixed at creation and keys its file and URLs. */
@Entity
@Table(name = "info_graphics")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = "season")
public class InfoGraphic extends BaseEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "season_id", nullable = false)
    private Season season;

    @Column(name = "sort_index", nullable = false)
    private int sortIndex;

    @Column(name = "title_line1", nullable = false, length = InfoGraphicContent.MAX_TITLE)
    private String titleLine1;

    @Column(name = "title_line2", length = InfoGraphicContent.MAX_TITLE)
    private String titleLine2;

    @Column(length = InfoGraphicContent.MAX_FOOTER)
    private String footer;

    @Column(nullable = false, length = 4300)
    private String bullets;

    @Column(nullable = false, length = InfoGraphicContent.MAX_SLUG)
    private String slug;

    @Column(name = "show_in_stream", nullable = false)
    private boolean showInStream;

    public InfoGraphicContent content() {
        return new InfoGraphicContent(titleLine1, titleLine2, footer, InfoGraphicContent.parseBullets(bullets));
    }

    public void apply(InfoGraphicContent content) {
        titleLine1 = content.titleLine1();
        titleLine2 = content.titleLine2();
        footer = content.footer();
        bullets = content.bulletText();
    }

    public String title() {
        return titleLine2 == null ? titleLine1 : titleLine1 + " " + titleLine2;
    }

    public List<String> bulletList() {
        return InfoGraphicContent.parseBullets(bullets);
    }
}
