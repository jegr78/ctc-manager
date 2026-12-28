package org.ctc.domain.stats;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** How many races each value has, the most common first, then by name. Races without a value are left out of {@code total}. */
public record Distribution<T>(List<Count<T>> counts, int total) {

    public Distribution { counts = List.copyOf(counts); }

    public record Count<T>(T value, int races) { }

    static <T> Distribution<T> of(List<RaceFact> races, Function<RaceFact, T> value, Function<T, String> name) {
        Map<T, Integer> found = new LinkedHashMap<>();
        races.stream().map(value).filter(Objects::nonNull).forEach(key -> found.merge(key, 1, Integer::sum));
        var counts = found.entrySet().stream().map(entry -> new Count<>(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt((Count<T> count) -> count.races()).reversed()
                        .thenComparing(count -> name.apply(count.value()), String.CASE_INSENSITIVE_ORDER)).toList();
        return new Distribution<>(counts, counts.stream().mapToInt(Count::races).sum());
    }

    /** The races of the most common value, 0 without any. */
    public int most() { return counts.isEmpty() ? 0 : counts.getFirst().races(); }

    /** Every value that shares the first place. */
    public List<T> leaders() {
        return counts.stream().filter(count -> count.races() == most()).map(Count::value).toList();
    }

    public int races(T value) {
        return counts.stream().filter(count -> count.value().equals(value)).mapToInt(Count::races).findFirst().orElse(0);
    }
}
