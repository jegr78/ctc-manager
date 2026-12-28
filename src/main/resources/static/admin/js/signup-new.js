/** Adds and removes people. Every row carries its position in names, IDs and labels. */
(function () {
    var people = document.getElementById('signup-people');
    var add = people.querySelector('[data-add-person]');
    var limit = Number(people.dataset.limit);
    var full = document.getElementById('people-limit');

    function rows() { return Array.from(people.querySelectorAll('.signup-person')); }

    function number(row, index) {
        row.querySelectorAll('*').forEach(function (element) {
            ['id', 'name', 'for', 'aria-describedby'].forEach(function (attribute) {
                var value = element.getAttribute(attribute);
                if (value === null) return;
                element.setAttribute(attribute, value.replace(/^(people\[?|person-|member-search-)\d+/, '$1' + index));
            });
            if (element.classList.contains('sr-only')) element.textContent = element.textContent.replace(/person \d+/, 'person ' + (index + 1));
        });
    }

    function update() {
        rows().forEach(number);
        add.disabled = rows().length >= limit;
        full.textContent = add.disabled ? 'A signup has at most ' + limit + ' rows. Remove one to add another person.' : '';
    }

    function empty(row) {
        row.querySelectorAll('input').forEach(function (input) { input.value = ''; });
        row.querySelectorAll('[aria-invalid]').forEach(function (field) { field.setAttribute('aria-invalid', 'false'); });
        row.querySelectorAll('.field-error, [role="status"]').forEach(function (text) { text.textContent = ''; });
        row.querySelector('[data-member-hits]').replaceChildren();
    }

    add.addEventListener('click', function () {
        var all = rows();
        var row = all[all.length - 1].cloneNode(true);
        empty(row);
        // A clone does not take over the chosen option.
        row.querySelector('select').value = all[all.length - 1].querySelector('select').value;
        add.before(row);
        update();
        row.dispatchEvent(new CustomEvent('person-added', {bubbles: true}));
        row.querySelector('select').focus();
    });

    people.addEventListener('click', function (event) {
        var button = event.target.closest('[data-remove-person]');
        if (!button) return;
        var row = button.closest('.signup-person');
        // The last row stays as the pattern for new ones.
        if (rows().length === 1) empty(row); else row.remove();
        update();
        add.focus();
    });

    people.querySelectorAll('[data-remove-person]').forEach(function (button) { button.hidden = false; });
    add.hidden = false;
    update();
})();

/** Sends the logo as text with the form, so that the choice survives a refusal. */
(function () {
    var file = document.getElementById('logoFile');
    var logo = document.getElementById('logo');
    var mistake = document.getElementById('logo-error');
    var maxBytes = 2 * 1024 * 1024;
    var choice = document.querySelector('[data-logo-choice]');
    var submit = file.form.querySelector('button[type="submit"]');
    var progress = document.getElementById('entry-status');
    var latest = 0;

    /** Locks the button and says why, or releases it without a text. */
    function lock(reason) {
        submit.disabled = !!reason;
        progress.textContent = reason;
    }

    function show(dataUrl) {
        var image = choice.querySelector('img');
        logo.value = dataUrl;
        choice.hidden = !dataUrl && !file.validationMessage;
        image.hidden = !dataUrl;
        if (dataUrl) image.src = dataUrl;
        else image.removeAttribute('src');
    }

    function refuse(message) {
        mistake.textContent = message;
        file.setAttribute('aria-invalid', String(!!message));
        // Without this the form would go out without the logo, although the input still names the file.
        file.setCustomValidity(message);
    }

    function refusal(chosen) {
        if (chosen.size === 0) return 'The logo file is empty.';
        return chosen.size > maxBytes ? 'The logo is larger than 2 MB.' : '';
    }

    file.addEventListener('change', function () {
        var ticket = ++latest;
        var chosen = file.files[0];
        refuse(chosen ? refusal(chosen) : '');
        show('');
        var readable = chosen && !mistake.textContent;
        lock(readable ? 'Reading the logo…' : '');
        if (!readable) return;
        var reader = new FileReader();
        reader.addEventListener('loadend', function () {
            if (ticket !== latest) return;
            lock('');
            if (reader.error) refuse('The logo could not be read. Choose it again.');
            show(reader.error ? '' : reader.result);
        });
        reader.readAsDataURL(chosen);
    });

    choice.querySelector('button').addEventListener('click', function () {
        latest++;
        file.value = '';
        lock('');
        refuse('');
        show('');
        file.focus();
    });

    // A second click would be refused as a duplicate of the first, although that one is stored.
    file.form.addEventListener('submit', function () { lock('Saving…'); });
    window.addEventListener('pageshow', function () { lock(''); });

    show(logo.value);
    file.disabled = false;
})();
