package org.ctc.admin.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class SeedForm {

	private UUID playoffId;
	private List<SeedEntry> seeds = new ArrayList<>();

	/** Takes over what a rejected form contained. Fixed teams stay, and a number only counts for the team it was entered for. */
	public void restore(SeedForm rejected, boolean teamsFixed) {
		for (var entry : seeds) {
			rejected.seeds.stream().filter(other -> other.slot == entry.slot && entry.matchupId.equals(other.matchupId))
					.filter(other -> !teamsFixed || Objects.equals(other.teamId, entry.teamId)).findFirst().ifPresent(other -> {
						entry.teamId = other.teamId;
						entry.seedNumber = other.seedNumber;
					});
		}
	}

	@Getter
	@Setter
	@NoArgsConstructor
	public static class SeedEntry {
		private UUID matchupId;
		private int slot;
		private UUID teamId;
		private Integer seedNumber;
	}
}
