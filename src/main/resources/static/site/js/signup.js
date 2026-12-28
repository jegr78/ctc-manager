(function () {
    'use strict';
    const page = document.getElementById('signup');
    if (!page) return;

    const UNAVAILABLE = 'Signups are currently unavailable. Please try again later.';
    const CLOSED = 'Signups are closed.';
    const ARRIVED = 'Your earlier attempt may have arrived although no answer came back. Ask on the CTC Discord server if you are unsure.';
    const STATE_LIMIT = 15000;
    // The application takes up to 60 seconds for the upload and 25 for the logo.
    const SEND_LIMIT = 120000;
    const LOGO_BYTES = 2 * 1024 * 1024;
    const LOGO_SIDE = 4096;
    const LOGO_TYPES = ['image/png', 'image/jpeg', 'image/webp', 'image/avif'];
    const NO_COLOR = '#808080';

    function part(id) { return document.getElementById(id); }

    const form = part('signup-form');
    const fields = part('signup-fields');
    const errors = part('signup-errors');
    const title = part('signup-title');
    const closes = part('signup-closes');
    const state = part('signup-state');
    const reload = part('signup-reload');
    const done = part('signup-done');
    const submit = part('signup-submit');
    const progress = part('signup-progress');
    const teamName = part('team-name');
    const shortName = part('team-short-name');
    const logoInput = part('team-logo');
    const preview = part('signup-preview');
    const heading = title.textContent;
    let season = '';
    let sending = false;
    let unanswered = false;

    /** Resolves with every answer the browser may read and rejects without one. */
    async function ask(path, options, limit) {
        const abort = new AbortController();
        const timer = setTimeout(function () { abort.abort(); }, limit);
        try {
            const request = {credentials: 'omit', cache: 'no-store', signal: abort.signal};
            const response = await fetch(page.dataset.signupUrl + path, Object.assign(request, options));
            const body = await response.json().catch(function () { return null; });
            return {status: response.status, ok: response.ok, body: body || {}};
        } finally {
            clearTimeout(timer);
        }
    }

    // ---- state

    function showState(text) {
        state.replaceChildren();
        if (!text) return;
        const notice = document.createElement('p');
        notice.className = 'signup-notice';
        notice.textContent = text;
        state.append(notice);
    }

    function showClosingTime(closesAt) {
        closes.textContent = 'Signups are open.';
        if (!closesAt) return;
        const time = document.createElement('time');
        time.dateTime = closesAt;
        time.textContent = window.ctcLocalTimes.dateTime.format(new Date(closesAt));
        closes.replaceChildren('Open until ', time, ' (' + Intl.DateTimeFormat().resolvedOptions().timeZone + ')');
    }

    async function load() {
        showState('Checking whether signups are open…');
        let answer = null;
        try {
            answer = await ask('/state', {}, STATE_LIMIT);
        } catch (noAnswer) {
            answer = null;
        }
        const known = answer && answer.ok && typeof answer.body.open === 'boolean';
        const open = known && answer.body.open;
        const again = document.activeElement === reload;
        showState(open ? '' : known ? CLOSED : UNAVAILABLE);
        reload.hidden = known;
        form.hidden = !open;
        closes.hidden = !open;
        if (open) {
            season = answer.body.season || '';
            title.textContent = (heading + ' ' + season).trim();
            showClosingTime(answer.body.closesAt);
        }
        if (again && known) title.focus();
    }

    // ---- messages

    function describe(control, id, add) {
        const ids = (control.getAttribute('aria-describedby') || '').split(' ').filter(function (other) { return other && other !== id; });
        if (add) ids.unshift(id);
        if (ids.length) control.setAttribute('aria-describedby', ids.join(' '));
        else control.removeAttribute('aria-describedby');
    }

    function markMistake(control, message) {
        const id = control.id + '-error';
        clearMistake(control);
        const text = document.createElement('p');
        text.id = id;
        text.className = 'signup-error';
        text.textContent = message;
        control.closest('.signup-field').append(text);
        control.setAttribute('aria-invalid', 'true');
        describe(control, id, true);
    }

    function clearMistake(control) {
        const text = part(control.id + '-error');
        if (!text) return;
        text.remove();
        control.removeAttribute('aria-invalid');
        describe(control, text.id, false);
        errors.querySelectorAll('li').forEach(function (item) { if (item.control === control) item.remove(); });
        if (!errors.querySelector('li')) hideErrors();
    }

    function hideErrors() {
        errors.hidden = true;
        errors.replaceChildren();
    }

    function clearAllMistakes() {
        form.querySelectorAll('[aria-invalid]').forEach(clearMistake);
        hideErrors();
    }

    function summaryItem(mistake) {
        const item = document.createElement('li');
        if (!mistake.control) {
            item.textContent = mistake.message;
            return item;
        }
        const link = document.createElement('a');
        link.href = '#' + mistake.control.id;
        link.textContent = mistake.message;
        link.addEventListener('click', function (event) {
            event.preventDefault();
            mistake.control.focus();
        });
        item.control = mistake.control;
        item.append(link);
        return item;
    }

    /** Lists the mistakes, marks their controls and moves the focus to the first one, or to the list when none has a control. */
    function showMistakes(headline, mistakes) {
        clearAllMistakes();
        const name = document.createElement('h2');
        name.textContent = headline;
        const list = document.createElement('ul');
        list.append.apply(list, mistakes.map(summaryItem));
        errors.replaceChildren(name, list);
        errors.hidden = false;
        mistakes.forEach(function (mistake) { if (mistake.control) markMistake(mistake.control, mistake.message); });
        const first = mistakes.find(function (mistake) { return mistake.control; });
        (first ? first.control : errors).focus();
    }

    // ---- colors

    const colors = Array.from(form.querySelectorAll('[data-color]')).map(function (field) {
        const picker = field.querySelector('input[type="color"]');
        const hex = field.querySelector('input[type="text"]');
        const clear = field.querySelector('button');
        const color = {name: field.dataset.color, hex: hex};

        color.value = function () {
            const value = hex.value.trim();
            return /^[0-9a-f]{6}$/i.test(value) ? '#' + value : value;
        };
        color.isValid = function () { return /^#[0-9a-f]{6}$/i.test(color.value()); };
        color.update = function () {
            clear.hidden = !hex.value;
            field.classList.toggle('is-chosen', color.isValid());
            if (color.isValid()) picker.value = color.value();
            else if (!hex.value) picker.value = NO_COLOR;
            updatePreview();
        };
        picker.addEventListener('input', function () {
            hex.value = picker.value;
            clearMistake(hex);
            color.update();
        });
        hex.addEventListener('input', color.update);
        hex.addEventListener('change', function () { hex.value = color.value(); });
        clear.addEventListener('click', function () {
            hex.value = '';
            clearMistake(hex);
            color.update();
            hex.focus();
        });
        return color;
    });

    // ---- logo

    let logo = null;
    let logoMistake = null;
    let logoImage = null;
    let latestLogo = 0;
    let logoReady = Promise.resolve();

    function dataUrl(blob) {
        return new Promise(function (resolve, reject) {
            const reader = new FileReader();
            reader.onload = function () { resolve(reader.result); };
            reader.onerror = reject;
            reader.readAsDataURL(blob);
        });
    }

    /** Resolves with the loaded image, or with null when this browser cannot show it. */
    function picture(url) {
        return new Promise(function (resolve) {
            const image = new Image();
            image.alt = 'Chosen logo';
            image.className = 'logo-outline';
            image.onload = function () { resolve(image); };
            image.onerror = function () { resolve(null); };
            image.src = url;
        });
    }

    function refusal(file) {
        if (file.size === 0) return 'The logo file is empty.';
        if (file.size > LOGO_BYTES) return 'The logo is larger than 2 MB.';
        // Some systems do not know the type of an AVIF file.
        return file.type && !LOGO_TYPES.includes(file.type) ? 'Choose a PNG, JPEG, WebP or AVIF image.' : null;
    }

    async function readLogo() {
        const ticket = ++latestLogo;
        const file = logoInput.files[0];
        const status = part('team-logo-status');
        logo = null;
        logoImage = null;
        logoMistake = file ? refusal(file) : null;
        status.textContent = '';
        part('team-logo-clear').hidden = !file;
        clearMistake(logoInput);
        if (file && !logoMistake) {
            try {
                // Kept in memory, because a file that changes before it is sent would break the request.
                const copy = new Blob([await file.arrayBuffer()], {type: file.type || 'image/avif'});
                const image = await picture(await dataUrl(copy));
                if (ticket !== latestLogo) return;
                logo = copy;
                logoImage = image;
                if (!image) status.textContent = 'This browser cannot show the image. You can still send it.';
                else if (Math.max(image.naturalWidth, image.naturalHeight) > LOGO_SIDE) {
                    logoImage = null;
                    logoMistake = 'The image is too large; the limit is ' + LOGO_SIDE + ' pixels per side.';
                }
            } catch (unreadable) {
                if (ticket !== latestLogo) return;
                logoMistake = 'The logo file could not be read. Choose it again.';
            }
        }
        if (logoMistake) markMistake(logoInput, logoMistake);
        updatePreview();
    }

    function removeLogo() {
        logoInput.value = '';
        logoReady = readLogo();
    }

    // ---- preview

    function colorItem(color) {
        const swatch = document.createElement('span');
        swatch.className = 'signup-swatch';
        swatch.style.setProperty('--swatch', color.value());
        const item = document.createElement('li');
        item.append(swatch, color.name.charAt(0).toUpperCase() + color.name.slice(1) + ' ' + color.value().toLowerCase());
        return item;
    }

    function updatePreview() {
        const chosen = colors.filter(function (color) { return color.isValid(); });
        preview.hidden = !logoImage && !chosen.length;
        if (chosen.length) preview.style.setProperty('--team', chosen[0].value());
        else preview.style.removeProperty('--team');
        part('signup-preview-logo').replaceChildren.apply(part('signup-preview-logo'), logoImage ? [logoImage] : []);
        preview.querySelector('.signup-preview-name').textContent = teamName.value.trim() || 'Your team';
        const list = preview.querySelector('ul');
        list.replaceChildren.apply(list, chosen.map(colorItem));
    }

    // ---- people

    let rowsMade = 0;
    const roles = Array.from(form.querySelectorAll('[data-role]'));

    function rowsOf(role) { return Array.from(role.querySelectorAll('.signup-person')); }

    function input(row, name) { return row.querySelector('[data-part="' + name + '"]'); }

    function isFilled(row) { return Boolean(input(row, 'name').value.trim() || input(row, 'discordName').value.trim()); }

    function filledRows() {
        return roles.flatMap(rowsOf).filter(isFilled);
    }

    function renumber(role) {
        const rows = rowsOf(role);
        rows.forEach(function (row, index) {
            const person = role.dataset.person + ' ' + (index + 1);
            const remove = row.querySelector('.signup-remove');
            row.setAttribute('aria-label', person);
            remove.setAttribute('aria-label', 'Remove ' + person.charAt(0).toLowerCase() + person.slice(1));
            remove.hidden = rows.length === 1;
        });
    }

    function addRow(role) {
        const row = part('signup-person-template').content.firstElementChild.cloneNode(true);
        rowsMade++;
        row.querySelectorAll('input').forEach(function (control) {
            control.id = 'person-' + rowsMade + '-' + control.dataset.part;
            control.parentElement.querySelector('label').htmlFor = control.id;
        });
        input(row, 'discordName').setAttribute('aria-describedby', 'signup-discord-hint');
        row.querySelector('.signup-remove').addEventListener('click', function () {
            const position = rowsOf(role).indexOf(row);
            row.querySelectorAll('input').forEach(clearMistake);
            row.remove();
            renumber(role);
            const rows = rowsOf(role);
            input(rows[Math.min(position, rows.length - 1)], 'name').focus();
        });
        role.querySelector('.signup-people').append(row);
        renumber(role);
        return row;
    }

    function resetPeople() {
        roles.forEach(function (role) {
            rowsOf(role).forEach(function (row) { row.remove(); });
            addRow(role);
        });
    }

    function firstInput(roleName, name) {
        return input(rowsOf(roles.find(function (role) { return !roleName || role.dataset.role === roleName; }))[0], name);
    }

    // ---- checks and sending

    function peopleMistakes(rows) {
        const mistakes = [];
        const needsDiscord = !rows.some(function (row) { return input(row, 'discordName').value.trim(); });
        roles.forEach(function (role, index) {
            const own = rowsOf(role).filter(isFilled);
            if (!own.length && role.dataset.role !== 'BROADCASTER') {
                mistakes.push({control: input(rowsOf(role)[0], 'name'), message: 'Enter at least one ' + role.dataset.person.toLowerCase() + '.'});
            }
            own.forEach(function (row) {
                if (!input(row, 'name').value.trim()) mistakes.push({control: input(row, 'name'), message: 'Name is required.'});
            });
            if (index === 0 && needsDiscord) {
                mistakes.push({control: firstInput(null, 'discordName'), message: 'Enter the Discord name of at least one person.'});
            }
        });
        return mistakes;
    }

    /** What the applicant can correct without asking the application, in the order of the page. */
    function findMistakes(rows) {
        const mistakes = [];
        if (!teamName.value.trim()) mistakes.push({control: teamName, message: 'Team name is required.'});
        if (!shortName.value.trim()) mistakes.push({control: shortName, message: 'Short name is required.'});
        colors.forEach(function (color) {
            if (color.value() && !color.isValid()) mistakes.push({control: color.hex, message: 'Enter the color as a hex value such as #ffdd00.'});
        });
        if (logoMistake) mistakes.push({control: logoInput, message: logoMistake});
        return mistakes.concat(peopleMistakes(rows));
    }

    function body(rows) {
        const signup = {name: teamName.value, shortName: shortName.value, ctcNote: part('ctcNote').value};
        colors.forEach(function (color) { if (color.value()) signup[color.name + 'Color'] = color.value(); });
        signup.people = rows.map(function (row) {
            return {
                role: row.closest('[data-role]').dataset.role,
                name: input(row, 'name').value,
                discordName: input(row, 'discordName').value
            };
        });
        const data = new FormData();
        data.append('signup', new Blob([JSON.stringify(signup)], {type: 'application/json'}));
        // The name of the file stays here, because it can name a person.
        if (logo) data.append('logo', logo, 'logo');
        return data;
    }

    /** The control a refusal names; the numbers of people count the rows that were sent. */
    function controlOf(field, rows) {
        const single = {
            name: teamName, shortName: shortName, logo: logoInput, manager: firstInput('MANAGER', 'name'),
            steward: firstInput('STEWARD', 'name'), discordName: firstInput(null, 'discordName')
        };
        colors.forEach(function (color) { single[color.name + 'Color'] = color.hex; });
        const person = /^people\[(\d+)\]\.(\w+)$/.exec(field || '');
        if (!person) return Object.hasOwn(single, field) ? single[field] : null;
        const row = rows[Number(person[1])];
        return row ? input(row, person[2] === 'discordName' ? 'discordName' : 'name') : null;
    }

    function setSending(active) {
        sending = active;
        // The button keeps the focus, so it is not disabled.
        if (active) submit.focus();
        submit.setAttribute('aria-disabled', String(active));
        fields.inert = active;
        progress.textContent = active ? 'Sending your signup…' : '';
    }

    function showRefusal(answer, rows) {
        const message = typeof answer.body.message === 'string' ? answer.body.message : UNAVAILABLE;
        const mistakes = [{control: controlOf(answer.body.field, rows), message: message}];
        // The hint that this browser cannot show the image would contradict the refusal.
        if (mistakes[0].control === logoInput) part('team-logo-status').textContent = '';
        if (answer.status === 409 && !answer.body.field) closes.textContent = CLOSED;
        if (answer.status === 409 && answer.body.field && unanswered) mistakes.push({control: null, message: ARRIVED});
        showMistakes(mistakes[0].control ? 'Please check your signup' : 'Your signup was not accepted', mistakes);
    }

    function showSuccess(team) {
        part('signup-done-text').textContent = team + ' has signed up' + (season ? ' for ' + season : '') + '.';
        reset();
        form.hidden = true;
        done.hidden = false;
        done.querySelector('h2').focus();
    }

    async function send(event) {
        event.preventDefault();
        if (sending) return;
        sending = true;
        await logoReady;
        const rows = filledRows();
        const mistakes = findMistakes(rows);
        if (mistakes.length) {
            sending = false;
            showMistakes('Please check your signup', mistakes);
            return;
        }
        clearAllMistakes();
        setSending(true);
        let answer = null;
        try {
            answer = await ask('', {method: 'POST', body: body(rows)}, SEND_LIMIT);
        } catch (noAnswer) {
            answer = null;
        }
        setSending(false);
        if (!answer) {
            unanswered = true;
            showMistakes('No answer', [{control: null, message: UNAVAILABLE}]);
        } else if (answer.ok) {
            showSuccess(answer.body.team || teamName.value.trim());
        } else {
            showRefusal(answer, rows);
        }
    }

    function reset() {
        clearAllMistakes();
        form.reset();
        unanswered = false;
        resetPeople();
        removeLogo();
        colors.forEach(function (color) { color.update(); });
    }

    roles.forEach(function (role) {
        role.querySelector('.signup-add').addEventListener('click', function () { input(addRow(role), 'name').focus(); });
    });
    form.addEventListener('input', function (event) {
        if (event.target.type !== 'file') clearMistake(event.target);
        if (event.target.dataset.part === 'discordName') clearMistake(firstInput(null, 'discordName'));
        if (event.target === teamName) updatePreview();
    });
    logoInput.addEventListener('change', function () { logoReady = readLogo(); });
    part('team-logo-clear').addEventListener('click', function () {
        removeLogo();
        logoInput.focus();
    });
    part('signup-again').addEventListener('click', function () {
        done.hidden = true;
        form.hidden = false;
        teamName.focus();
    });
    reload.addEventListener('click', load);
    form.addEventListener('submit', send);
    resetPeople();
    load();
})();
