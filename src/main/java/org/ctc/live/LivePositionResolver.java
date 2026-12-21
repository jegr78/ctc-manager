package org.ctc.live;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LivePositionResolver {

    public enum LiveSource { TELEMETRY, NO_SENDER, MANUAL }

    public record Placed(UUID driverId, Integer position, Integer entered, LiveSource source) { }

    public record Resolution(List<Placed> rows, List<String> warnings) { }

    private LivePositionResolver() {
    }

    public static Resolution resolve(LiveMode mode, List<UUID> drivers, Map<UUID, Integer> telemetry,
                                     Map<UUID, Integer> manual) {
        List<String> warnings = new ArrayList<>();
        List<Placed> rows = mode == LiveMode.MANUAL
                ? resolveManual(drivers, manual)
                : resolveTelemetry(drivers, telemetry, manual, warnings);
        List<Placed> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(Placed::position, Comparator.nullsLast(Comparator.naturalOrder())));
        return new Resolution(List.copyOf(sorted), List.copyOf(warnings));
    }

    private static List<Placed> resolveManual(List<UUID> drivers, Map<UUID, Integer> manual) {
        List<Placed> rows = new ArrayList<>();
        for (UUID id : drivers) {
            Integer value = manual.get(id);
            rows.add(new Placed(id, value, value, LiveSource.MANUAL));
        }
        return rows;
    }

    private static List<Placed> resolveTelemetry(List<UUID> drivers, Map<UUID, Integer> telemetry,
                                                 Map<UUID, Integer> manual, List<String> warnings) {
        int size = drivers.size();
        Map<UUID, Placed> placed = new HashMap<>();
        Set<Integer> taken = new HashSet<>();
        Set<Integer> duplicated = new HashSet<>();
        List<UUID> noSender = new ArrayList<>();
        for (UUID id : drivers) {
            Integer position = telemetry.get(id);
            if (position == null) {
                noSender.add(id);
            } else if (position < 1 || position > size) {
                warnings.add("Telemetry position %d is outside 1..%d".formatted(position, size));
                noSender.add(id);
            } else {
                if (!taken.add(position) && duplicated.add(position)) {
                    warnings.add("Telemetry position %d is reported twice".formatted(position));
                }
                placed.put(id, new Placed(id, position, manual.get(id), LiveSource.TELEMETRY));
            }
        }

        List<Integer> gaps = new ArrayList<>();
        for (int p = 1; p <= size; p++) {
            if (!taken.contains(p)) {
                gaps.add(p);
            }
        }
        if (gaps.size() != noSender.size()) {
            warnings.add("%d gaps for %d drivers without sender".formatted(gaps.size(), noSender.size()));
        }

        List<UUID> entered = noSender.stream().filter(id -> manual.get(id) != null)
                .sorted(Comparator.comparing(manual::get)).toList();
        List<Integer> free = new ArrayList<>(gaps);
        List<UUID> collided = new ArrayList<>();
        for (UUID id : entered) {
            if (free.remove(manual.get(id))) {
                placed.put(id, new Placed(id, manual.get(id), manual.get(id), LiveSource.NO_SENDER));
            } else {
                collided.add(id);
            }
        }
        int next = 0;
        for (UUID id : collided) {
            Integer position = next < free.size() ? free.get(next++) : null;
            placed.put(id, new Placed(id, position, manual.get(id), LiveSource.NO_SENDER));
        }
        boolean singleGap = !telemetry.isEmpty() && noSender.size() == 1 && gaps.size() == 1;
        for (UUID id : noSender) {
            if (!placed.containsKey(id)) {
                Integer position = singleGap ? gaps.get(0) : null;
                placed.put(id, new Placed(id, position, null, LiveSource.NO_SENDER));
            }
        }
        return drivers.stream().map(placed::get).toList();
    }
}
