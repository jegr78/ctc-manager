(function () {
    const root = document.querySelector('[data-position-order]');
    if (!root) return;
    const body = root.querySelector('[data-position-list]');
    const toolbar = root.querySelector('[data-position-toolbar]');
    const status = root.querySelector('[data-position-status]');
    const telemetryHint = root.querySelector('[data-telemetry-hint]');
    const rows = Array.from(body.children);
    let dragged = null;

    if (!telemetryMode() || root.hasAttribute('data-resubmitted')) {
        body.querySelectorAll('[data-position]').forEach(function (field) { if (field.value || !telemetryMode()) field.dataset.edited = 'true'; });
    }

    function kind() { return toolbar.querySelector('[name=arrange]:checked').value; }
    function input(row, of) { return row.querySelector('[data-position="' + (of || kind()) + '"]'); }
    function label() { return kind() === 'quali' ? 'qualifying position ' : 'position '; }
    function telemetryMode() {
        const mode = root.querySelector('[name=mode]:checked');
        return Boolean(mode) && mode.value === 'TELEMETRY';
    }
    function shown(row, of) {
        const cell = row.querySelector('[data-shown="' + of + '"]');
        return cell ? Number(cell.textContent) || 0 : 0;
    }

    /** Racecast's qualifying order shows as positions that no entry holds. */
    function telemetryDecides() {
        if (!telemetryMode()) return false;
        return kind() === 'race' || !root.hasAttribute('data-resubmitted') && rows.some(function (row) {
            return shown(row, 'quali') > 0 && shown(row, 'quali') !== Number(input(row, 'quali').defaultValue);
        });
    }

    /** In telemetry mode the shown position counts, otherwise the entered one. */
    function value(row, of) {
        const field = input(row, of);
        if (field.disabled) return 0;
        const entered = Math.max(Number(field.value) || 0, 0);
        const typed = (of || kind()) === 'quali' && field.dataset.edited;
        return telemetryMode() && !typed ? shown(row, of || kind()) || entered : entered;
    }

    /** Manual mode uses only entries, so choosing it fills them with what telemetry mode showed. */
    function enterShown(of) {
        const fields = rows.map(function (row) { return input(row, of); });
        const taken = fields.filter(function (field) { return field.dataset.edited; }).map(function (field) { return Number(field.value); });
        rows.forEach(function (row, index) {
            if (fields[index].dataset.edited) return;
            const position = shown(row, of);
            const free = position > 0 && taken.indexOf(position) < 0;
            if (free) taken.push(position);
            write(row, of, free ? position : '');
        });
    }

    function enterShownFastestLap() {
        const chosen = root.querySelector('[name=fastestLapDriverId]:checked');
        if (chosen && chosen.value) return;
        const row = rows.find(function (candidate) { return candidate.querySelector('[data-live=fastest]').textContent.trim() !== ''; });
        if (row) row.querySelector('[name=fastestLapDriverId]').checked = true;
    }

    function placed() {
        return rows.filter(function (row) { return value(row) > 0; })
            .sort(function (first, second) { return value(first) - value(second); });
    }

    function open() { return rows.filter(function (row) { return !input(row).disabled && value(row) === 0; }); }

    function refresh() {
        const order = placed();
        const locked = telemetryDecides();
        rows.forEach(function (row) {
            const index = order.indexOf(row);
            const fixed = locked || input(row).disabled;
            row.querySelector('[data-position-up]').disabled = fixed || index === 0;
            row.querySelector('[data-position-down]').disabled = fixed || index < 0 || index === order.length - 1;
            row.querySelector('[data-position-handle]').draggable = !fixed;
        });
        if (telemetryHint) telemetryHint.hidden = !locked;
    }

    /** Moves the other rows around the anchor, which keeps its focus or its running drag. */
    function sort(anchor) {
        const disabled = rows.filter(function (row) { return input(row).disabled; });
        const order = placed().concat(open(), disabled);
        const at = order.indexOf(anchor);
        order.forEach(function (row, index) {
            if (index < at) body.insertBefore(row, anchor);
            else if (index !== at) body.appendChild(row);
        });
        refresh();
    }

    function write(row, of, position) {
        const field = input(row, of);
        field.dataset.edited = 'true';
        if (field.value === String(position)) return;
        field.value = position;
        field.dispatchEvent(new Event('change', { bubbles: true }));
    }

    function freePosition(taken) {
        for (let position = 1; position <= Number(input(rows[0]).max); position++) {
            if (taken.indexOf(position) < 0) return position;
        }
        return 0;
    }

    /** Gaps stay while a driver has no position yet, because one of them may be that driver's. */
    function assign(order) {
        let positions = placed().map(function (row) { return value(row); });
        const added = order.length > positions.length;
        if (added) positions.push(freePosition(positions));
        const complete = open().length === (added ? 1 : 0);
        if (complete || new Set(positions).size < positions.length) positions = order.map(function (row, index) { return index + 1; });
        positions.sort(function (first, second) { return first - second; });
        order.forEach(function (row, index) { write(row, kind(), positions[index]); });
    }

    function full(row) {
        if (value(row) > 0 || placed().length < Number(input(row).max)) return false;
        status.textContent = 'All positions are taken.';
        return true;
    }

    function announce(row) { status.textContent = row.dataset.driverName + ' moved to ' + label() + value(row) + '. Not saved yet.'; }

    function step(row, up) {
        const order = placed();
        const index = order.indexOf(row);
        if (index < 0) {
            if (full(row)) return;
            write(row, kind(), freePosition(order.map(function (other) { return value(other); })));
        } else {
            order.splice(index, 1);
            order.splice(index + (up ? -1 : 1), 0, row);
            assign(order);
        }
        sort();
        announce(row);
    }

    body.addEventListener('click', function (event) {
        const button = event.target.closest('[data-position-up], [data-position-down]');
        if (!button) return;
        const row = button.closest('tr');
        const up = button.hasAttribute('data-position-up');
        step(row, up);
        (button.disabled ? row.querySelector(up ? '[data-position-down]' : '[data-position-up]') : button).focus();
    });

    body.addEventListener('dragstart', function (event) {
        const handle = event.target.closest ? event.target.closest('[data-position-handle]') : null;
        if (!handle) return;
        dragged = handle.closest('tr');
        dragged.classList.add('dragging');
        event.dataTransfer.effectAllowed = 'move';
        event.dataTransfer.setData('text/plain', dragged.dataset.driverName);
        event.dataTransfer.setDragImage(dragged, 0, 0);
        const row = dragged;
        setTimeout(function () { if (dragged === row) sort(row); });
    });

    body.addEventListener('dragover', function (event) {
        if (!dragged) return;
        event.preventDefault();
        const target = event.target.closest('tr');
        if (!target || target === dragged) return;
        const bounds = target.getBoundingClientRect();
        body.insertBefore(dragged, event.clientY < bounds.top + bounds.height / 2 ? target : target.nextSibling);
    });

    body.addEventListener('drop', function (event) {
        if (!dragged) return;
        event.preventDefault();
        if (full(dragged)) return;
        const order = placed().filter(function (row) { return row !== dragged; });
        let before = dragged.previousElementSibling;
        while (before && order.indexOf(before) < 0) before = before.previousElementSibling;
        order.splice(before ? order.indexOf(before) + 1 : 0, 0, dragged);
        assign(order);
        announce(dragged);
    });

    body.addEventListener('dragend', function () {
        if (!dragged) return;
        dragged.classList.remove('dragging');
        dragged = null;
        sort();
    });

    root.querySelector('[data-use-quali]').addEventListener('click', function () {
        const starters = rows.filter(function (row) { return !input(row, 'race').disabled; });
        if (!starters.some(function (row) { return value(row, 'quali') > 0; })) {
            status.textContent = 'Enter the qualifying positions first.';
            return;
        }
        if (telemetryMode()) root.querySelector('[name=mode][value=MANUAL]').click();
        toolbar.querySelector('[name=arrange][value=race]').checked = true;
        const grid = starters.map(function (row) { return value(row, 'quali'); });
        const complete = grid.every(Boolean);
        const sorted = grid.slice().sort(function (first, second) { return first - second; });
        starters.forEach(function (row, index) {
            write(row, 'race', complete ? sorted.indexOf(grid[index]) + 1 : grid[index] || '');
        });
        sort();
        status.textContent = 'The race starts in qualifying order. Not saved yet.';
    });

    root.addEventListener('change', function (event) {
        if (event.target.name === 'mode' && !telemetryMode()) {
            enterShown('race');
            enterShown('quali');
            enterShownFastestLap();
        }
        if (event.target.name === 'mode' || event.target.name === 'arrange') sort();
        else refresh();
    });
    root.addEventListener('positions-shown', refresh);
    root.addEventListener('input', function (event) {
        if (event.target.matches('[data-position]')) event.target.dataset.edited = 'true';
        refresh();
    });
    root.querySelectorAll('[data-position-control]').forEach(function (element) { element.hidden = false; });
    sort();
})();
