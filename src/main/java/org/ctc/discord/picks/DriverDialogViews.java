package org.ctc.discord.picks;

import static org.ctc.discord.picks.PickInteractionViews.escape;
import static org.ctc.discord.picks.PickInteractionViews.optionLabel;

import java.util.List;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.service.DriverSearchService;

/** What the dialogs of /lineup and /roster share: pages of a long list, the typed new driver and the question behind similar names. */
final class DriverDialogViews {
    static final int DRIVERS_PER_PAGE = 25;

    private DriverDialogViews() { }

    record Page<T>(List<T> rows, int index, int count) {
        boolean hasPrevious() { return index > 0; }
        boolean hasNext() { return index + 1 < count; }
    }

    /** The requested page, or the nearest one that exists. */
    static <T> Page<T> page(List<T> all, int requested, int size) {
        int count = Math.max(1, (all.size() + size - 1) / size);
        int index = Math.max(0, Math.min(requested, count - 1));
        return new Page<>(all.subList(index * size, Math.min(all.size(), (index + 1) * size)), index, count);
    }

    /** The entry of a typed new driver, or null and the {@code problem} to show if the text is no PSN ID. */
    record Typed(LineupPayload.Entry entry, String problem) { }

    static Typed typed(String psnId, String displayName) {
        try {
            return new Typed(LineupPayload.Entry.proposal(psnId, displayName), "");
        } catch (IllegalArgumentException rejected) {
            return new Typed(null, escape(rejected.getMessage()) + ".");
        }
    }

    static String similarText(String typed, List<DriverSearchService.Hit> similar) {
        return "These drivers already exist and match " + escape(typed) + ". Choose the driver if he is one of them. Nothing has been added yet."
                + (similar.size() < DriverSearchService.LIMIT ? "" : " Type more of the name to narrow the list.");
    }

    static String addTypedLabel(String psnId) { return "Add " + psnId + " as a new driver"; }

    /** One option for each driver, with the driver's ID as value. */
    static List<PickGatewayModal.Option> options(List<DriverSearchService.Hit> similar) {
        return similar.stream().map(hit -> new PickGatewayModal.Option(optionLabel(hit.label()), hit.driverId().toString())).toList();
    }
}
