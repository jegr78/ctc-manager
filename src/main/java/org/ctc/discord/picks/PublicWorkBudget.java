package org.ctc.discord.picks;

import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;

/** Worker permits shared by the answers of /stats and /teamcard and by autocomplete; one worker always stays free for private commands. */
@Component
public class PublicWorkBudget {
    private final Semaphore slots;

    public PublicWorkBudget(PickGatewaySettings settings) {
        this.slots = new Semaphore(Math.max(1, settings.getWorkers() - 1));
    }

    Semaphore slots() { return slots; }
}
