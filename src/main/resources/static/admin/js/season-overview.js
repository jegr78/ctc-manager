(function () {
    var setup = document.getElementById('season-setup');
    var editDialog = document.getElementById('seasonTeamModal');
    var replaceDialog = document.getElementById('replaceTeamModal');
    if (!setup || !editDialog || !replaceDialog) return;

    document.querySelectorAll('[data-open-season-setup]').forEach(function (link) {
        link.addEventListener('click', function () { setup.open = true; });
    });
    if (window.location.hash === '#season-setup') setup.open = true;

    var maxPeople = 200;
    var peopleList = document.getElementById('season-people-list');
    var addPerson = document.getElementById('season-people-add');
    var personRow = document.getElementById('season-person-row');
    var shownPeople;
    var shownIds;

    var logoInput = document.getElementById('season-logo-override');
    var maxLogoBytes = 10 * 1024 * 1024;
    // The characters SignupText refuses on the server.
    var forbiddenCharacters = /[\p{Cc}\p{Cf}\p{Cs}\u2028\u2029]/u;

    function checkLogo() {
        var file = logoInput.files[0];
        var message = '';
        if (file && file.size === 0) message = 'This file is empty.';
        if (file && file.size > maxLogoBytes) message = 'This file is larger than 10 MB.';
        logoInput.setCustomValidity(message);
    }

    function checkName(input) {
        input.setCustomValidity(forbiddenCharacters.test(input.value)
            ? 'The name contains an invisible character. Delete it and type the name again.' : '');
    }

    logoInput.addEventListener('change', checkLogo);
    peopleList.addEventListener('input', function (event) {
        if (event.target.dataset.field === 'name') checkName(event.target);
    });

    function renumberPeople() {
        Array.from(peopleList.children).forEach(function (row, index) {
            var number = index + 1;
            [['role', 'Role'], ['name', 'Name'], ['discordUserId', 'Discord user ID']].forEach(function (field) {
                var input = row.querySelector('[data-field="' + field[0] + '"]');
                input.id = 'season-person-' + index + '-' + field[0];
                input.setAttribute('aria-label', field[1] + ' of person ' + number);
                input.previousElementSibling.htmlFor = input.id;
            });
            row.querySelector('[data-remove-person]').setAttribute('aria-label', 'Remove person ' + number);
        });
        addPerson.disabled = peopleList.children.length >= maxPeople;
    }

    function appendPerson(person) {
        var row = personRow.content.firstElementChild.cloneNode(true);
        row.dataset.id = person.id || '';
        row.querySelectorAll('[data-field]').forEach(function (input) { input.value = person[input.dataset.field] || ''; });
        peopleList.append(row);
        return row;
    }

    function readPeople() {
        return Array.from(peopleList.children).map(function (row) {
            var person = { id: row.dataset.id || null };
            row.querySelectorAll('[data-field]').forEach(function (input) { person[input.dataset.field] = input.value; });
            return person;
        });
    }

    function showPeople(seasonTeamId) {
        peopleList.replaceChildren();
        Array.from(document.getElementById('people-' + seasonTeamId).content.children).forEach(function (person) {
            appendPerson(person.dataset);
        });
        renumberPeople();
        var people = readPeople();
        shownPeople = JSON.stringify(people);
        shownIds = people.map(function (person) { return person.id; }).join(',');
    }

    addPerson.addEventListener('click', function () {
        var row = appendPerson({});
        renumberPeople();
        row.querySelector('select').focus();
    });
    peopleList.addEventListener('click', function (event) {
        var remove = event.target.closest('[data-remove-person]');
        if (!remove) return;
        var row = remove.closest('li');
        var next = row.nextElementSibling || row.previousElementSibling;
        row.remove();
        renumberPeople();
        (next ? next.querySelector('select') : addPerson).focus();
    });
    // One part each, because the server takes at most 50 parts in a multipart form. An unchanged list stays out, so the server keeps its own.
    editDialog.querySelector('form').addEventListener('formdata', function (event) {
        var people = JSON.stringify(readPeople());
        if (people === shownPeople) return;
        event.formData.set('people', new Blob([people], { type: 'application/json' }));
        event.formData.set('shownPeople', shownIds);
    });

    document.querySelectorAll('.season-team-edit').forEach(function (button) {
        button.addEventListener('click', function () {
            var data = button.dataset;
            editDialog.querySelector('form').reset();
            checkLogo();
            document.getElementById('modalSeasonTeamId').value = data.id;
            document.getElementById('modalTitle').textContent = 'Edit ' + data.shortname;
            ['Primary', 'Secondary', 'Accent'].forEach(function (field) {
                var key = field.toLowerCase();
                document.getElementById('modal' + field).value = data[key] || '';
                document.getElementById('modal' + field + 'Picker').value = data[key] || data['eff' + field];
            });
            document.getElementById('modalLogoPreview').hidden = !data.logo;
            document.getElementById('modalLogoImg').src = data.logo || '';
            showPeople(data.id);
            editDialog.showModal();
        });
    });

    document.querySelectorAll('.replace-team-btn').forEach(function (button) {
        button.addEventListener('click', function () {
            replaceDialog.querySelector('form').reset();
            document.getElementById('replacePredecessorId').value = button.dataset.teamId;
            document.getElementById('replaceModalTitle').textContent = 'Replace ' + button.dataset.teamName;
            replaceDialog.showModal();
        });
    });
    document.querySelectorAll('[data-dialog-close]').forEach(function (button) {
        button.addEventListener('click', function () { button.closest('dialog').close(); });
    });
    [editDialog, replaceDialog].forEach(function (dialog) {
        dialog.addEventListener('click', function (event) {
            if (event.target !== dialog) return;
            var bounds = dialog.getBoundingClientRect();
            if (event.clientX < bounds.left || event.clientX > bounds.right
                    || event.clientY < bounds.top || event.clientY > bounds.bottom) dialog.close();
        });
    });
})();
