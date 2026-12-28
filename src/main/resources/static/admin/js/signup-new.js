/** Adds and removes people. Every row carries its position in names, IDs and labels. */
(function () {
    var people = document.getElementById('signup-people');
    var add = people.querySelector('[data-add-person]');
    var limit = Number(people.dataset.limit);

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
    var status = document.getElementById('logo-status');
    var choice = document.querySelector('[data-logo-choice]');
    var submit = file.form.querySelector('button[type="submit"]');
    var latest = 0;

    function show(dataUrl) {
        logo.value = dataUrl;
        choice.hidden = !dataUrl;
        if (dataUrl) choice.querySelector('img').src = dataUrl;
        else choice.querySelector('img').removeAttribute('src');
    }

    file.addEventListener('change', function () {
        var ticket = ++latest;
        var chosen = file.files[0];
        show('');
        status.textContent = '';
        submit.disabled = !!chosen;
        if (!chosen) return;
        var reader = new FileReader();
        reader.addEventListener('loadend', function () {
            if (ticket !== latest) return;
            submit.disabled = false;
            if (reader.error) status.textContent = 'This file could not be read. Choose it again.';
            else show(reader.result);
        });
        reader.readAsDataURL(chosen);
    });

    choice.querySelector('button').addEventListener('click', function () {
        latest++;
        file.value = '';
        show('');
        file.focus();
    });

    show(logo.value);
})();
