(() => {
    'use strict';

    const POLL_MS = 5000;
    const board = document.getElementById('live-board');
    if (!board || typeof fetch !== 'function') return;
    const stateUrl = board.dataset.stateUrl;

    const el = (tag, className, text) => {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = String(text);
        return node;
    };

    const swatch = (color) => {
        const node = el('span', 'live-swatch');
        node.style.backgroundColor = color;
        return node;
    };

    const side = (team, second) => {
        const node = el('span', second ? 'live-side live-side--second' : 'live-side');
        const name = el('span', null, team.shortName);
        if (second) node.append(name);
        if (team.color) node.append(swatch(team.color));
        if (!second) node.append(name);
        return node;
    };

    const scoreCard = (kind, labelParts, provisional, points, state) => {
        const card = el('div', 'live-score-card');
        card.dataset.score = kind;
        const label = el('p', 'live-score-card__label');
        labelParts.forEach(([text, className]) => label.append(el('span', className, text)));
        if (provisional) label.append(el('span', 'live-provisional', 'Provisional'));
        const score = el('p', 'live-score');
        score.append(side(state.first, false), el('span', 'live-score__value', points.first + ' : ' + points.second),
            side(state.second, true));
        card.append(label, score);
        return card;
    };

    const renderScores = (state) => {
        const cards = [scoreCard('leg', [[state.current.label], [state.current.status, 'live-status']],
            state.current.provisional, state.current.points, state)];
        if (state.legs.length > 1) {
            cards.push(scoreCard('total', [['Match total']], state.totalProvisional, state.total, state));
        }
        document.getElementById('live-scores').replaceChildren(...cards);
    };

    const renderLegs = (state) => {
        document.getElementById('live-legs').replaceChildren(...state.legs.map((leg) => {
            const item = el('li', leg.current ? 'live-leg--current' : null);
            item.append(el('span', 'live-leg__label', leg.label), el('span', 'live-status', leg.status),
                el('span', 'live-leg__points', leg.points.first + ' : ' + leg.points.second));
            if (leg.provisional) item.append(el('span', 'live-provisional', 'Provisional'));
            return item;
        }));
    };

    const dash = (value) => (value === null || value === undefined ? '–' : value);

    const renderRows = (state) => {
        document.getElementById('live-positions-heading').textContent = state.current.label + ' · ' + state.current.status;
        document.getElementById('live-rows').replaceChildren(...state.current.rows.map((row) => {
            const tr = el('tr');
            const team = el('td', 'live-team');
            if (row.color) team.append(swatch(row.color));
            team.append(el('span', null, row.team));
            tr.append(el('td', 'live-pos', row.outcome || dash(row.position)), el('td', 'live-driver', row.psnId), team,
                el('td', null, dash(row.quali)), el('td', null, row.fastestLap ? 'FL' : ''),
                el('td', 'live-points', row.points));
            return tr;
        }));
        document.getElementById('live-empty').hidden = state.current.rows.length > 0;
    };

    const renderTime = (iso) => {
        const time = document.getElementById('live-updated');
        if (!iso) {
            time.removeAttribute('datetime');
            time.textContent = '–';
            return;
        }
        time.setAttribute('datetime', iso);
        time.textContent = new Date(iso).toLocaleString(undefined,
            { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit' });
    };

    const render = (state) => {
        document.getElementById('live-title').textContent = state.title;
        renderScores(state);
        renderLegs(state);
        renderRows(state);
        renderTime(state.updatedAt);
    };

    const notice = (text) => {
        document.getElementById('live-notice').textContent = text;
    };

    const retryAfterMs = (response) => {
        const seconds = Number(response.headers.get('Retry-After'));
        return seconds > 0 ? seconds * 1000 : 0;
    };

    const poll = async () => {
        let delay = POLL_MS;
        try {
            const response = await fetch(stateUrl, { cache: 'no-store', credentials: 'omit' });
            if (response.status === 404) {
                notice('This live page is no longer available.');
                return;
            }
            if (response.ok) {
                render(await response.json());
                notice('');
            } else if (response.status === 429) {
                delay = Math.max(POLL_MS, retryAfterMs(response));
                notice('Too many requests, retrying shortly.');
            } else {
                notice('Connection lost, retrying.');
            }
        } catch (ignored) {
            notice('Connection lost, retrying.');
        }
        window.setTimeout(poll, delay);
    };

    renderTime(document.getElementById('live-updated').getAttribute('datetime'));
    window.setTimeout(poll, POLL_MS);
})();
