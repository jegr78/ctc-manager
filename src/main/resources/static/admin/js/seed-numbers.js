(() => {
    const form = document.querySelector('form[data-first-seed]');
    if (!form) return;
    const first = Number(form.dataset.firstSeed);
    const slots = Array.from(form.querySelectorAll('.seed-team-slot'), slot => ({
        team: slot.querySelector('select, input[name$=".teamId"]'), number: slot.querySelector('.seed-input')
    })).filter(slot => slot.number);
    const place = slot => Number((slot.team.selectedOptions?.[0] ?? slot.team).dataset.place) || null;

    // Same rule as SeedingData.seedNumber, for teams that are chosen but not saved yet.
    const suggestion = (slot, places) => {
        const own = place(slot);
        const alone = own && places.filter(other => other === own).length === 1;
        return alone ? String(first + places.filter(other => other < own).length) : '';
    };
    const suggest = () => {
        const places = slots.map(place).filter(Boolean);
        slots.filter(slot => !slot.typed).forEach(slot => { slot.number.value = suggestion(slot, places); });
    };
    const places = slots.map(place).filter(Boolean);
    slots.forEach(slot => {
        // Stored numbers and those of a rejected form were typed before the page was opened.
        slot.typed = form.dataset.suggests !== 'true' || slot.number.value !== suggestion(slot, places);
        slot.number.addEventListener('input', () => { slot.typed = true; });
        slot.team.addEventListener('change', suggest);
    });
    document.getElementById('suggest-seeds').addEventListener('click', () => {
        slots.forEach(slot => { slot.typed = false; });
        suggest();
        const missing = slots.filter(slot => slot.team.value && !slot.number.value).length;
        document.getElementById('suggest-seeds-status').textContent = 'Numbers filled from the regular season table.'
            + (missing ? ' Enter the empty ones yourself, those teams have no place of their own there.' : '') + ' Save to store them.';
    });
})();
