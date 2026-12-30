package org.ctc.dataimport;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Team;
import org.springframework.stereotype.Component;

/** Compares driver names without their team tags, because drivers rename themselves when they change teams. */
@Component
@RequiredArgsConstructor
public class DriverNameComparison {

	private static final double CONTAINED = 0.9;

	private final DriverMatchingService matching;

	/** A name without team tags and separators, split from its trailing number. */
	public record Core(String name, String number, String original) {}

	public record Match(double score, String reason) {}

	/** The parts of the short names that count as team tags. */
	public static Set<String> tags(List<Team> teams) {
		return teams.stream().flatMap(team -> parts(team.getShortName()))
				.filter(part -> part.length() > 1 && !part.chars().allMatch(Character::isDigit))
				.collect(Collectors.toSet());
	}

	/** Keeps a trailing number in the name when fewer than three characters would remain without it. */
	public static Core core(String name, Set<String> tags) {
		var untagged = parts(name).filter(part -> !tags.contains(part)).collect(Collectors.joining());
		var joined = untagged.isEmpty() ? parts(name).collect(Collectors.joining()) : untagged;
		var withoutNumber = joined.replaceFirst("\\d+$", "");
		return withoutNumber.length() >= 3 ? new Core(withoutNumber, joined.substring(withoutNumber.length()).replaceFirst("^0+(?=\\d)", ""), name)
				: new Core(joined, "", name);
	}

	/** The similarity from 0 to 1, 0 for different trailing numbers. */
	public Match compare(Core first, Core second) {
		if (!first.number().isEmpty() && !second.number().isEmpty() && !first.number().equals(second.number())) {
			return new Match(0, "");
		}
		var names = first.original() + " and " + second.original();
		if (first.name().equals(second.name())) {
			return new Match(1, names + ": same name apart from team tag, separators and number");
		}
		int shorter = Math.min(first.name().length(), second.name().length());
		double spelling = shorter < 4 ? 0 : matching.calculateSimilarity(first.name(), second.name());
		boolean contained = shorter >= 5 && (first.name().contains(second.name()) || second.name().contains(first.name()));
		return contained && spelling < CONTAINED ? new Match(CONTAINED, names + ": one name contains the other")
				: new Match(spelling, names + ": similar spelling (" + Math.round(spelling * 100) + " %)");
	}

	private static Stream<String> parts(String name) {
		return Arrays.stream(name.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")).filter(part -> !part.isEmpty());
	}
}
