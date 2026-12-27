(function () {
    var root = document.getElementById('race-live');
    if (!root) return;
    var POLL_MS = 5000;
    var form = document.getElementById('live-form');
    var chatLine = document.getElementById('live-chat-line');
    var copy = document.getElementById('live-copy');
    var copyStatus = document.getElementById('live-copy-status');
    var states = {};

    function text(value) {
        return value === null || value === undefined ? '' : String(value);
    }

    function manualSelected() {
        var checked = form && form.querySelector('input[name="mode"]:checked');
        return Boolean(checked) && checked.value === 'MANUAL';
    }

    function applyEditable() {
        if (!form) return;
        var manual = manualSelected();
        form.querySelectorAll('input[data-live-input="race"]').forEach(function (input) {
            var row = input.closest('tr');
            var editable = manual || states[row.dataset.driverId] === true;
            input.readOnly = !editable;
        });
    }

    if (form) {
        form.querySelectorAll('input[data-live-input="race"]').forEach(function (input) {
            var row = input.closest('tr');
            states[row.dataset.driverId] = row.dataset.raceEditable === 'true';
        });
        applyEditable();
        form.addEventListener('change', function (event) {
            if (event.target.name === 'mode') applyEditable();
        });
    }

    if (copy && chatLine && navigator.clipboard) {
        copy.hidden = false;
        copy.addEventListener('click', function () {
            navigator.clipboard.writeText(chatLine.textContent.trim()).then(function () {
                copyStatus.textContent = 'Copied';
            }, function () {
                copyStatus.textContent = 'Copy failed; select the line instead';
            });
        });
    }

    function setText(id, value) {
        var element = document.getElementById(id);
        if (element) element.textContent = value;
    }

    function update(state) {
        setText('live-leg-score', state.firstShortName + ' ' + state.legPoints[0] + ' : ' + state.legPoints[1] + ' '
            + state.secondShortName);
        setText('live-total', state.firstShortName + ' ' + state.total[0] + ' : ' + state.total[1] + ' '
            + state.secondShortName);
        setText('live-telemetry', state.telemetryLabel);
        setText('live-chat-line', state.chatLine);

        var warnings = document.getElementById('live-warnings');
        if (warnings) {
            while (warnings.firstChild) warnings.removeChild(warnings.firstChild);
            (state.warnings || []).forEach(function (warning) {
                var item = document.createElement('li');
                item.textContent = warning;
                warnings.appendChild(item);
            });
            warnings.hidden = !state.warnings || state.warnings.length === 0;
        }

        (state.rows || []).forEach(function (row) {
            var tr = root.querySelector('tr[data-driver-id="' + CSS.escape(row.driverId) + '"]');
            if (!tr) return;
            var cells = {
                position: text(row.position),
                source: text(row.sourceLabel),
                shift: text(row.shift),
                quali: text(row.qualiPosition),
                fastest: row.fastestLap ? 'FL' : '',
                points: text(row.points)
            };
            Object.keys(cells).forEach(function (key) {
                var cell = tr.querySelector('[data-live="' + key + '"]');
                if (cell) cell.textContent = cells[key];
            });
            states[row.driverId] = row.raceEditable === true;
        });
        applyEditable();
        if (form) form.dispatchEvent(new Event('positions-shown'));

        var note = document.getElementById('live-revision-note');
        if (note) note.hidden = !state.saved && String(state.revision) === root.dataset.revision;
    }

    var url = root.dataset.stateUrl;
    if (!url) return;
    var busy = false;
    function connectionLost(lost) {
        var note = document.getElementById('live-poll-note');
        if (note) note.hidden = !lost;
    }
    function poll() {
        if (busy || document.hidden) return;
        busy = true;
        fetch(url, { headers: { Accept: 'application/json' }, credentials: 'same-origin' })
            .then(function (response) {
                var type = response.headers.get('Content-Type') || '';
                if (!response.ok || type.indexOf('application/json') === -1) return null;
                return response.json();
            })
            .then(function (state) {
                if (state) update(state);
                connectionLost(!state);
            })
            .catch(function () { connectionLost(true); })
            .then(function () { busy = false; });
    }
    setInterval(poll, POLL_MS);
}());
