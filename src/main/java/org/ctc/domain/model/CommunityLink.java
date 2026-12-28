package org.ctc.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/** A link on the community links page of the website. */
@Entity
@Table(name = "community_links")
@Getter
@Setter
@NoArgsConstructor
@ToString
public class CommunityLink extends BaseEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = CommunityLinkValues.MAX_NAME)
    private String name;

    @Column(nullable = false, unique = true, length = WebAddress.MAX_LENGTH)
    private String url;

    @Column(name = "sort_index", nullable = false)
    private int sortIndex;
}
