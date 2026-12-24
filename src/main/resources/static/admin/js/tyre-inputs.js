(() => {
    document.querySelectorAll('[data-tyre-inputs]').forEach(form => {
        const available = form.querySelector('[data-available-tyres]');
        const mandatory = form.querySelector('[data-mandatory-tyres]');
        const status = form.querySelector('[data-tyre-choice-status]');
        const all = form.querySelector('[data-all-tyres]');
        if (!available || !mandatory) return;

        const boxes = () => Array.from(available.querySelectorAll('input[type="checkbox"]'));
        const label = input => input.closest('label').querySelector('span').textContent;
        const ticked = group => Array.from(group.querySelectorAll('input[type="checkbox"]:checked'));

        function mandatoryOption(value, text, checked) {
            const option = document.createElement('label');
            option.className = 'pick-check-option';
            const input = document.createElement('input');
            input.type = 'checkbox'; input.name = 'mandatoryTyres'; input.value = value;
            input.id = mandatory.id + '-' + value; input.checked = checked;
            option.htmlFor = input.id;
            const span = document.createElement('span'); span.textContent = text;
            option.append(input, span);
            return option;
        }

        function summarize() {
            if (!status) return;
            const chosen = ticked(available);
            const required = ticked(mandatory);
            const families = new Set(chosen.map(input => input.dataset.tyreFamily));
            status.textContent = !chosen.length ? 'No tyres chosen yet. Setup graphics and the trailer need them.'
                : ticked(form).some(input => input.id.endsWith('Tyres-saved')) ? 'This older text is kept until you choose tyres.'
                : families.size > 1 ? 'Choose either Racing or Sports tyres, not both.'
                : 'Available: ' + chosen.map(label).join(', ') + '. Mandatory: '
                    + (required.length ? required.map(label).join(', ') : 'none') + '.';
        }

        function update() {
            const required = new Set(ticked(mandatory).map(input => input.value));
            const chosen = ticked(available).filter(input => input.dataset.tyreFamily);
            const oneFamily = new Set(chosen.map(input => input.dataset.tyreFamily)).size === 1;
            const marker = document.createElement('input');
            marker.type = 'hidden'; marker.name = '_mandatoryTyres'; marker.value = 'on';
            mandatory.replaceChildren(marker, ...(oneFamily ? chosen : [])
                .map(input => mandatoryOption(input.value, label(input), required.has(input.value))));
            summarize();
        }

        available.addEventListener('change', event => {
            // A saved text that is no known compound cannot be combined with compounds.
            boxes().filter(input => input !== event.target && !input.dataset.tyreFamily !== !event.target.dataset.tyreFamily)
                .forEach(input => { input.checked = false; });
            update();
        });
        mandatory.addEventListener('change', summarize);
        form.querySelector('[data-update-mandatory]')?.remove();
        if (all) {
            all.hidden = false;
            all.addEventListener('click', () => {
                boxes().forEach(input => { input.checked = input.dataset.tyreFamily === 'RACING'; });
                ticked(mandatory).forEach(input => { input.checked = false; });
                update();
            });
        }
    });
})();
