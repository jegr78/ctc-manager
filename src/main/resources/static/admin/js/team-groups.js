/* Offers only teams of the home team's group as opponents. */
window.ctcTeamGroups = (home, away) => {
    if (!home || !away) return () => {};
    const stored = home.value && away.value ? {home: home.value, away: away.value} : null;
    function filter() {
        const own = home.selectedOptions[0];
        const group = own?.dataset.group;
        for (const option of away.options) {
            const other = option.dataset.group;
            const kept = stored && home.value === stored.home && option.value === stored.away;
            const excluded = !kept && Boolean(option.value) && (option.value === home.value || Boolean(group && other && group !== other));
            option.hidden = excluded;
            option.disabled = excluded;
        }
        if (away.selectedOptions[0]?.disabled) away.value = '';
    }
    home.addEventListener('change', filter);
    filter();
    return filter;
};
