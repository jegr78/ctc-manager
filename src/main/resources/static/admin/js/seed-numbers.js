(() => {
    const form = document.querySelector('form[data-first-seed]');
    if (!form) return;
    const first = Number(form.dataset.firstSeed);
    const slots = Array.from(form.querySelectorAll('.seed-team-slot'), slot => ({
        team: slot.querySelector('select'), number: slot.querySelector('.seed-input')
    }));
    const place = slot => Number(slot.team.selectedOptions[0]?.dataset.place) || null;

    // Same rule as SeedingData.seedNumber, for teams that are chosen but not saved yet.
    const suggest = () => {
        const places = slots.map(place).filter(Boolean);
        slots.filter(slot => !slot.typed).forEach(slot => {
            const own = place(slot);
            const alone = own && places.filter(other => other === own).length === 1;
            slot.number.value = alone ? first + places.filter(other => other < own).length : '';
        });
    };
    slots.forEach(slot => {
        slot.number.addEventListener('input', () => { slot.typed = true; });
        slot.team.addEventListener('change', suggest);
    });
})();
