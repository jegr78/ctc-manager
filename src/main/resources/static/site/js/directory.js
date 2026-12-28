(function () {
    var PAGE_SIZE = 25;
    var tools = document.querySelector('.directory-tools');
    var table = document.querySelector('.overview-table');
    var pagers = Array.from(document.querySelectorAll('.directory-pager'));
    if (!tools || !table || !pagers.length) return;
    var search = document.getElementById('search-input');
    var season = document.getElementById('season-filter');
    var reset = document.getElementById('directory-reset');
    var count = document.getElementById('directory-count');
    var empty = document.getElementById('directory-empty');
    var rows = Array.from(table.querySelectorAll('.overview-row'));
    var page = 1;
    var applied = {};

    function matches(row, query) {
        return (!season.value || row.dataset.seasons.split(' ').includes(season.value))
            && row.dataset.search.toLocaleLowerCase().includes(query);
    }

    function update() {
        var query = search.value.trim().toLocaleLowerCase();
        var found = rows.filter(function (row) { return matches(row, query); });
        var pages = Math.max(1, Math.ceil(found.length / PAGE_SIZE));
        page = Math.min(Math.max(page, 1), pages);
        var first = (page - 1) * PAGE_SIZE;
        var shown = found.slice(first, first + PAGE_SIZE);
        rows.forEach(function (row) { row.hidden = !shown.includes(row); });
        count.textContent = (pages > 1 ? (first + 1) + ' to ' + (first + shown.length) + ' of ' : '')
            + found.length + ' ' + (found.length === 1 ? count.dataset.unit : count.dataset.plural);
        empty.hidden = found.length > 0 || (!query && !season.value);
        reset.disabled = !search.value && !season.value;
        applied = { search: search.value, season: season.value };
        pagers.forEach(function (pager) { showPager(pager, pages); });
        remember();
    }

    function showPager(pager, pages) {
        pager.hidden = pages === 1;
        pager.replaceChildren();
        if (pages === 1) return;
        pager.append(button('Previous', page - 1, page === 1));
        var last = 0;
        for (var number = 1; number <= pages; number++) {
            if (number !== 1 && number !== pages && Math.abs(number - page) > 1) continue;
            if (number - last > 1) pager.append(gap());
            pager.append(pageButton(number));
            last = number;
        }
        pager.append(button('Next', page + 1, page === pages));
    }

    function button(text, target, disabled) {
        var control = document.createElement('button');
        control.type = 'button';
        control.textContent = text;
        control.disabled = disabled;
        control.addEventListener('click', function () {
            page = target;
            update();
            pagers[0].querySelector('[aria-current]').focus({ preventScroll: true });
            pagers[0].scrollIntoView({ behavior: 'instant' });
        });
        return control;
    }

    function pageButton(number) {
        var control = button(String(number), number, false);
        control.setAttribute('aria-label', 'Page ' + number);
        if (number === page) control.setAttribute('aria-current', 'page');
        return control;
    }

    function gap() {
        var dots = document.createElement('span');
        dots.setAttribute('aria-hidden', 'true');
        dots.textContent = '…';
        return dots;
    }

    function remember() {
        var address = new URL(window.location.href);
        put(address, 'search', search.value.trim());
        put(address, 'season', season.value);
        put(address, 'page', page > 1 ? String(page) : '');
        try {
            window.history.replaceState(window.history.state, '', address);
        } catch (refused) {
            // The sandboxed preview may not change its address.
        }
    }

    function put(address, name, value) {
        if (value) address.searchParams.set(name, value);
        else address.searchParams.delete(name);
    }

    function restore() {
        var state = new URL(window.location.href).searchParams;
        search.value = state.get('search') || '';
        season.value = state.get('season') || '';
        if (season.selectedIndex < 0) season.value = '';
        page = /^\d+$/.test(state.get('page')) ? Number(state.get('page')) : 1;
        update();
    }

    function filter() {
        page = 1;
        update();
    }

    search.addEventListener('input', filter);
    season.addEventListener('change', filter);
    reset.addEventListener('click', function () {
        search.value = '';
        season.value = '';
        filter();
        search.focus();
    });
    // Some browsers fill the controls again after the scripts ran.
    window.addEventListener('pageshow', function () {
        if (search.value !== applied.search || season.value !== applied.season) restore();
    });
    tools.hidden = false;
    restore();
})();
