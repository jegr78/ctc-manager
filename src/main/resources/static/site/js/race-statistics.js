(function () {
    var PAGE_SIZE = 10;

    function chooseSeason() {
        var choice = document.querySelector('.st-season');
        var select = choice.querySelector('select');
        function showCurrent() {
            Array.from(select.options).forEach(function (option) { option.selected = option.defaultSelected; });
        }
        choice.querySelector('button').addEventListener('click', function () { window.location.assign(select.value); });
        // Coming back restores the season that was chosen to leave the page.
        window.addEventListener('pageshow', showCurrent);
        document.querySelector('.st-seasons').hidden = true;
        choice.hidden = false;
    }

    /** Finds "Mégane" for "megane", whatever the language of the browser. */
    function plain(text) {
        return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
    }

    function pageListing(listing) {
        var tools = listing.querySelector('.st-tools');
        if (!tools) return;
        var search = tools.querySelector('input');
        var status = tools.querySelector('[role=status]');
        var table = listing.querySelector('table');
        var nothing = listing.querySelector('.st-nothing');
        var pager = listing.querySelector('.directory-pager');
        var rows = Array.from(listing.querySelectorAll('.st-item'));
        var words = new Map(rows.map(function (row) { return [row, plain(row.dataset.search)]; }));
        var name = listing.dataset.list;
        var page = 1;
        var applied = '';

        function update() {
            var query = plain(search.value.trim());
            var found = rows.filter(function (row) { return words.get(row).includes(query); });
            var pages = Math.max(1, Math.ceil(found.length / PAGE_SIZE));
            page = Math.min(Math.max(page, 1), pages);
            var first = (page - 1) * PAGE_SIZE;
            var shown = found.slice(first, first + PAGE_SIZE);
            rows.forEach(function (row) { row.hidden = !shown.includes(row); });
            status.textContent = (pages > 1 ? (first + 1) + ' to ' + (first + shown.length) + ' of ' : '')
                + found.length + ' ' + (found.length === 1 ? listing.dataset.unit : listing.dataset.plural);
            table.hidden = found.length === 0;
            nothing.hidden = found.length > 0;
            applied = search.value;
            showPager(pages);
            remember();
        }

        function showPager(pages) {
            pager.hidden = pages === 1;
            pager.replaceChildren(button('Previous', page - 1, page === 1));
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
                pager.querySelector('[aria-current]').focus({ preventScroll: true });
                tools.scrollIntoView({ behavior: 'instant' });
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
            put(address, name, search.value.trim());
            put(address, name + '-page', page > 1 ? String(page) : '');
            try {
                window.history.replaceState(window.history.state, '', address);
            } catch (refused) {
                // The sandboxed preview may not change its address.
            }
        }

        function put(address, key, value) {
            if (value) address.searchParams.set(key, value);
            else address.searchParams.delete(key);
        }

        function restore() {
            var state = new URL(window.location.href).searchParams;
            search.value = state.get(name) || '';
            page = /^\d+$/.test(state.get(name + '-page')) ? Number(state.get(name + '-page')) : 1;
            update();
        }

        search.addEventListener('input', function () {
            page = 1;
            update();
        });
        // Some browsers fill the search again after the scripts ran.
        window.addEventListener('pageshow', function () { if (search.value !== applied) restore(); });
        tools.hidden = false;
        restore();
    }

    var tip = document.getElementById('statistics-tip');
    var tipped = null;

    function hideTip() {
        if (tipped) tipped.removeAttribute('aria-describedby');
        tipped = null;
        tip.hidden = true;
    }

    function showTip(target, x, y) {
        if (target !== tipped) {
            hideTip();
            tipped = target;
            tip.textContent = target.dataset.tip;
            // A label already says what the tooltip shows.
            if (!target.hasAttribute('aria-label')) target.setAttribute('aria-describedby', tip.id);
            tip.hidden = false;
        }
        tip.style.left = Math.max(8, Math.min(x, document.documentElement.clientWidth - tip.offsetWidth - 8)) + 'px';
        tip.style.top = (y - tip.offsetHeight - 12 < 8 ? y + 20 : y - tip.offsetHeight - 12) + 'px';
    }

    function followPointer(event) {
        var target = event.target.closest && event.target.closest('[data-tip]');
        if (target) showTip(target, event.clientX + 12, event.clientY);
        else if (!focused()) hideTip();
    }

    function focused() {
        return tipped !== null && tipped.matches(':focus-visible');
    }

    function showAt(target) {
        var box = target.getBoundingClientRect();
        showTip(target, box.left, box.top + 8);
    }

    /** One tab stop per chart; the arrow keys move between its values. */
    function focusByKeyboard(chart) {
        var marks = Array.from(chart.querySelectorAll('[data-tip]'));
        if (marks.length === 0) return;
        var columns = chart.matches('tbody') ? chart.rows[0].querySelectorAll('[data-tip]').length : 1;
        marks.forEach(function (mark, index) { mark.setAttribute('tabindex', index === 0 ? '0' : '-1'); });
        chart.addEventListener('focusin', function (event) { showAt(event.target); });
        chart.addEventListener('focusout', hideTip);
        chart.addEventListener('keydown', function (event) {
            var steps = { ArrowRight: 1, ArrowLeft: -1, ArrowDown: columns, ArrowUp: -columns };
            var next = marks[marks.indexOf(event.target) + steps[event.key]];
            if (!(event.key in steps)) return;
            event.preventDefault();
            if (!next) return;
            event.target.setAttribute('tabindex', '-1');
            next.setAttribute('tabindex', '0');
            next.focus();
        });
    }

    /** Paging shortens the lists above a jump target after the browser went there. */
    function returnToJumpTarget() {
        var arrival = window.performance.getEntriesByType('navigation')[0];
        var target = document.getElementById(window.location.hash.slice(1));
        if (target && arrival && arrival.type === 'navigate') target.scrollIntoView({ behavior: 'instant' });
    }

    chooseSeason();
    document.querySelectorAll('.st-listing').forEach(pageListing);
    returnToJumpTarget();
    document.querySelectorAll('[data-tips]').forEach(focusByKeyboard);
    document.addEventListener('pointermove', followPointer);
    document.addEventListener('pointerdown', followPointer);
    document.documentElement.addEventListener('pointerleave', function () { if (!focused()) hideTip(); });
    document.addEventListener('keydown', function (event) { if (event.key === 'Escape') hideTip(); });
    // Moving the focus can scroll the page.
    window.addEventListener('scroll', function () {
        if (focused()) showAt(tipped);
        else hideTip();
    }, { passive: true });
})();
