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
    let sent;
    function unlock() {
        if (!sent) return;
        clearTimeout(sent);
        sent = undefined;
        submit.disabled = false;
    }

    // No event reports a request stopped in the browser, so Escape and a pause release the button again.
    form.addEventListener('submit', () => {
        submit.disabled = true;
        sent = setTimeout(unlock, 10000);
    });
    document.addEventListener('keydown', event => { if (event.key === 'Escape') unlock(); });
    window.addEventListener('pageshow', event => {
        if (event.persisted) unlock();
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
