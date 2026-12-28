(() => {
    const form = document.getElementById('import-execute-form');
    if (!form) return;
    const submit = form.querySelector('button[type="submit"]');
    const card = document.getElementById('replace-results');
    const confirmation = document.getElementById('overwrite');

    /** Shows the results that the chosen races lose and asks for the confirmation only then. */
    function showReplacement() {
        if (!card) return;
        for (const line of card.querySelectorAll('[data-race-name]')) {
            line.hidden = form.querySelector(`input[name="${line.dataset.raceName}"]:checked`)?.value !== line.dataset.raceValue;
        }
        const replaces = card.querySelector('li:not([hidden])') !== null;
        card.hidden = !replaces;
        confirmation.required = replaces;
        submit.textContent = replaces ? 'Replace Results' : 'Execute Import';
        submit.classList.toggle('btn-danger', replaces);
        submit.classList.toggle('btn-primary', !replaces);
    }

    form.addEventListener('change', event => {
        if (!event.target.matches('#race-choice input')) return;
        if (confirmation) confirmation.checked = false;
        showReplacement();
    });
    let sent = false;
    form.addEventListener('submit', () => { sent = submit.disabled = true; });
    window.addEventListener('pageshow', event => {
        if (event.persisted && sent) sent = submit.disabled = false;
        showReplacement();
    });
    form.addEventListener('change', event => {
        const select = event.target;
        if (!(select instanceof HTMLSelectElement) || !select.name.startsWith('confirm_')) return;
        for (const other of form.querySelectorAll('select')) {
            if (other.name === select.name) other.value = select.value;
        }
    });
})();
