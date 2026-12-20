(function () {
    'use strict';
    var DAY_MS = 86400000;
    var UPCOMING_LIMIT = 10;
    var TICK_MS = 60000;

    var dateTime = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
    var timeOnly = new Intl.DateTimeFormat(undefined, {hour: '2-digit', minute: '2-digit'});
    var dateTimeYear = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit'});
    var dateOnly = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC'});
    var dateOnlyYear = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC'});
    var monthTitle = new Intl.DateTimeFormat(undefined, {month: 'long', year: 'numeric'});
    var longDay = new Intl.DateTimeFormat(undefined, {weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'});
    var weekdayShort = new Intl.DateTimeFormat(undefined, {weekday: 'short', timeZone: 'UTC'});
    var weekdayLong = new Intl.DateTimeFormat(undefined, {weekday: 'long', timeZone: 'UTC'});

    function pad(n) { return String(n).padStart(2, '0'); }
    function dayKey(date) { return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate()); }
    function dateParts(text) { return text.split('-').map(Number); }
    function localDate(text) { var p = dateParts(text); return new Date(p[0], p[1] - 1, p[2]); }
    function utcDate(text) { var p = dateParts(text); return new Date(Date.UTC(p[0], p[1] - 1, p[2])); }
    function startOfDay(date) { return new Date(date.getFullYear(), date.getMonth(), date.getDate()); }
    function addDays(date, days) { return new Date(date.getFullYear(), date.getMonth(), date.getDate() + days); }
    function monthIndex(date) { return date.getFullYear() * 12 + date.getMonth(); }

    function element(tag, className, text) {
        var node = document.createElement(tag);
        if (className) node.className = className;
        if (text) node.textContent = text;
        return node;
    }

    function liveBadge() {
        var badge = element('span', 'calendar-live', 'Live');
        badge.hidden = true;
        return badge;
    }

    function textOf(article, selector) {
        var node = article.querySelector(selector);
        return node ? node.textContent.trim() : '';
    }

    function readEvent(article) {
        var event = {article: article, title: textOf(article, '.calendar-event-title'),
            location: textOf(article, '.calendar-event-location'), link: article.querySelector('.calendar-event-title a'), nodes: []};
        if (article.dataset.allDay === 'true') {
            var first = localDate(article.dataset.startDate);
            var end = localDate(article.dataset.endDate);
            var utcFirst = utcDate(article.dataset.startDate);
            var utcLast = new Date(Math.max(utcFirst.getTime(), utcDate(article.dataset.endDate).getTime() - DAY_MS));
            event.start = first.getTime();
            event.end = end.getTime();
            event.firstDay = first;
            event.lastDay = new Date(Math.max(first.getTime(), addDays(end, -1).getTime()));
            event.year = utcFirst.getUTCFullYear();
            event.label = dateOnly.format(utcFirst) + (utcLast > utcFirst ? ' – ' + dateOnly.format(utcLast) : '');
            event.yearLabel = dateOnlyYear.format(utcFirst) + (utcLast > utcFirst ? ' – ' + dateOnlyYear.format(utcLast) : '');
        } else {
            event.start = Date.parse(article.dataset.start);
            event.end = Date.parse(article.dataset.end);
            var start = new Date(event.start);
            event.firstDay = startOfDay(start);
            event.lastDay = startOfDay(new Date(Math.max(event.start, event.end - 1)));
            var sameDay = event.lastDay.getTime() === event.firstDay.getTime();
            var endTime = new Date(event.end);
            event.year = start.getFullYear();
            event.label = dateTime.format(start) + ' – ' + (sameDay ? timeOnly.format(endTime) : dateTime.format(endTime));
            event.yearLabel = dateTimeYear.format(start) + ' – ' + (sameDay ? timeOnly.format(endTime) : dateTimeYear.format(endTime));
        }
        return event;
    }

    function labelFor(event, year) {
        return event.year === year ? event.label : event.yearLabel;
    }

    function eventTime(event, label) {
        var time = element('time', 'calendar-event-time', label);
        time.dateTime = event.article.querySelector('time').dateTime;
        return time;
    }

    function eventTitle(event, className) {
        var title = element('span', className);
        if (event.link) {
            var link = event.link.cloneNode(false);
            link.textContent = event.title;
            title.appendChild(link);
        } else {
            title.textContent = event.title;
        }
        return title;
    }

    function appendDetails(item, event) {
        var source = event.article.querySelector('details.calendar-event-details');
        if (source) item.appendChild(source.cloneNode(true));
    }

    function eventItem(event, className, label) {
        var item = element('li', className);
        item.appendChild(eventTime(event, label));
        var heading = eventTitle(event, 'calendar-upcoming-title');
        var badge = liveBadge();
        heading.appendChild(badge);
        item.appendChild(heading);
        if (event.location) item.appendChild(element('span', 'calendar-upcoming-location', event.location));
        appendDetails(item, event);
        return {node: item, badge: badge};
    }

    function regroupByLocalMonth(list, events) {
        list.querySelectorAll('.calendar-month-group').forEach(function (group) { group.remove(); });
        var groups = [];
        var current = null;
        events.forEach(function (event) {
            if (monthIndex(event.firstDay) !== current) {
                current = monthIndex(event.firstDay);
                var group = element('section', 'calendar-month-group');
                group.appendChild(element('h3', null, monthTitle.format(event.firstDay)));
                list.appendChild(group);
                groups.push(group);
            }
            groups[groups.length - 1].appendChild(event.article);
        });
        return groups;
    }

    function countdown(milliseconds) {
        var minutes = Math.max(1, Math.ceil(milliseconds / 60000));
        var days = Math.floor(minutes / 1440);
        var hours = Math.floor((minutes % 1440) / 60);
        var rest = minutes % 60;
        if (days > 0) return 'starts in ' + days + 'd ' + pad(hours) + 'h';
        if (hours > 0) return 'starts in ' + hours + 'h ' + pad(rest) + 'm';
        return 'starts in ' + rest + 'm';
    }

    function applyState(entry, event) {
        entry.node.classList.toggle('is-past', event.past);
        entry.node.classList.toggle('is-live', event.live);
        if (entry.badge) entry.badge.hidden = !event.live;
    }

    function showLocalTimes(cal) {
        cal.events.forEach(function (event) {
            var time = event.article.querySelector('time');
            time.textContent = event.label;
            var badge = liveBadge();
            time.after(badge);
            event.nodes.push({node: event.article, badge: badge});
            var entry = eventItem(event, 'calendar-upcoming-item', labelFor(event, cal.labelYear));
            cal.upcomingList.appendChild(entry.node);
            event.item = entry.node;
            event.nodes.push(entry);
        });
    }

    function indexDays(cal) {
        cal.byDay = new Map();
        cal.firstMonth = cal.currentMonth;
        cal.lastMonth = cal.currentMonth;
        cal.events.forEach(function (event) {
            cal.firstMonth = Math.min(cal.firstMonth, monthIndex(event.firstDay));
            cal.lastMonth = Math.max(cal.lastMonth, monthIndex(event.lastDay));
            for (var day = event.firstDay; day <= event.lastDay; day = addDays(day, 1)) {
                var key = dayKey(day);
                if (!cal.byDay.has(key)) cal.byDay.set(key, []);
                cal.byDay.get(key).push(event);
            }
        });
    }

    function renderDayList(cal) {
        var dayList = cal.dayList;
        cal.dynamicNodes = cal.dynamicNodes.filter(function (entry) { return !dayList.contains(entry.node); });
        dayList.textContent = '';
        var inMonth = cal.selectedKey && cal.month.querySelector('[data-date="' + cal.selectedKey + '"]');
        if (!inMonth) {
            dayList.appendChild(element('p', 'text-dim', 'Select a day to list its events.'));
            return;
        }
        dayList.appendChild(element('h3', 'calendar-day-heading', longDay.format(localDate(cal.selectedKey))));
        var dayEvents = cal.byDay.get(cal.selectedKey) || [];
        if (!dayEvents.length) {
            dayList.appendChild(element('p', 'text-dim', 'No events on this day.'));
            return;
        }
        var items = element('ul', 'calendar-day-items');
        dayEvents.forEach(function (event) {
            var entry = eventItem(event, 'calendar-day-item', event.label);
            items.appendChild(entry.node);
            cal.dynamicNodes.push({entry: entry, event: event, node: entry.node});
            applyState(entry, event);
        });
        dayList.appendChild(items);
    }

    function selectDay(cal, key) {
        cal.selectedKey = key;
        cal.month.querySelectorAll('button.calendar-day').forEach(function (button) {
            button.setAttribute('aria-pressed', String(button.parentElement.dataset.date === key));
        });
        renderDayList(cal);
    }

    function weekdayHeader(table) {
        var headRow = table.createTHead().insertRow();
        for (var weekday = 0; weekday < 7; weekday++) {
            var reference = new Date(Date.UTC(2024, 0, 1 + weekday));
            var header = element('th', null, weekdayShort.format(reference));
            header.scope = 'col';
            header.abbr = weekdayLong.format(reference);
            headRow.appendChild(header);
        }
    }

    function dayButton(cal, date, dayNumber) {
        var key = dayKey(date);
        var dayEvents = cal.byDay.get(key) || [];
        var button = element('button', 'calendar-day');
        button.type = 'button';
        button.setAttribute('aria-pressed', String(key === cal.selectedKey));
        button.setAttribute('aria-label', longDay.format(date) + (key === cal.todayKey ? ', today' : '')
            + ', ' + dayEvents.length + (dayEvents.length === 1 ? ' event' : ' events')
            + (dayEvents.length ? ': ' + dayEvents.map(function (event) { return event.title; }).join(', ') : ''));
        if (key === cal.todayKey) button.setAttribute('aria-current', 'date');
        button.appendChild(element('span', 'calendar-day-number', String(dayNumber)));
        var chips = element('span', 'calendar-day-events');
        dayEvents.forEach(function (event) {
            var chip = element('span', 'calendar-day-event', event.title);
            chips.appendChild(chip);
            var entry = {node: chip};
            cal.dynamicNodes.push({entry: entry, event: event, node: chip});
            applyState(entry, event);
        });
        button.appendChild(chips);
        button.addEventListener('click', selectDay.bind(null, cal, key));
        return button;
    }

    function renderMonth(cal) {
        var month = cal.month;
        var focused = document.activeElement && month.contains(document.activeElement)
            ? document.activeElement.closest('[data-date]') : null;
        var focusedKey = focused ? focused.dataset.date : null;
        var year = Math.floor(cal.shownMonth / 12);
        var monthNumber = cal.shownMonth % 12;
        cal.title.textContent = monthTitle.format(new Date(year, monthNumber, 1));
        cal.previousButton.hidden = false;
        cal.nextButton.hidden = false;
        cal.previousButton.disabled = cal.shownMonth <= cal.firstMonth;
        cal.nextButton.disabled = cal.shownMonth >= cal.lastMonth;

        month.textContent = '';
        cal.dynamicNodes = [];
        var table = element('table', 'calendar-grid');
        table.setAttribute('aria-labelledby', 'calendar-month-title');
        weekdayHeader(table);
        var body = table.createTBody();
        var offset = (new Date(year, monthNumber, 1).getDay() + 6) % 7;
        var length = new Date(year, monthNumber + 1, 0).getDate();
        var row = null;
        for (var cell = 0; cell < Math.ceil((offset + length) / 7) * 7; cell++) {
            if (cell % 7 === 0) row = body.insertRow();
            var td = row.insertCell();
            var dayNumber = cell - offset + 1;
            if (dayNumber < 1 || dayNumber > length) continue;
            var date = new Date(year, monthNumber, dayNumber);
            var key = dayKey(date);
            td.dataset.date = key;
            if (key === cal.todayKey) td.className = 'calendar-today';
            td.appendChild(dayButton(cal, date, dayNumber));
        }
        month.appendChild(table);
        cal.dayList = element('div', 'calendar-day-list');
        cal.dayList.id = 'calendar-day-events';
        cal.dayList.setAttribute('aria-live', 'polite');
        month.appendChild(cal.dayList);
        renderDayList(cal);
        if (focusedKey) {
            var target = month.querySelector('[data-date="' + focusedKey + '"] button');
            if (target) target.focus();
        }
    }

    function renderNext(cal, event, now) {
        var nextCard = cal.nextCard;
        nextCard.textContent = '';
        nextCard.hidden = !event;
        if (!event) return;
        var card = element('div', 'calendar-next-card');
        card.appendChild(element('p', 'calendar-next-label', 'Next event'));
        card.appendChild(eventTitle(event, 'calendar-next-title'));
        if (event.location) card.appendChild(element('p', 'calendar-next-location', event.location));
        card.appendChild(eventTime(event, labelFor(event, cal.labelYear)));
        var status = element('p', 'calendar-countdown', event.live ? 'Live now' : countdown(event.start - now));
        if (event.live) status.classList.add('calendar-countdown-live');
        card.appendChild(status);
        nextCard.appendChild(card);
    }

    function refreshYearLabels(cal, now) {
        var year = new Date(now).getFullYear();
        if (year === cal.labelYear) return;
        cal.labelYear = year;
        cal.events.forEach(function (event) {
            event.item.querySelector('time').textContent = labelFor(event, cal.labelYear);
        });
    }

    function updateEventStates(cal, now) {
        var upcoming = 0;
        var next = null;
        cal.events.forEach(function (event) {
            event.past = event.end <= now;
            event.live = !event.past && event.start <= now;
            event.article.hidden = event.past;
            event.item.hidden = event.past || upcoming >= UPCOMING_LIMIT;
            if (!event.past) {
                upcoming++;
                if (!next) next = event;
            }
            event.nodes.forEach(function (entry) { applyState(entry, event); });
        });
        cal.groups.forEach(function (group) {
            group.hidden = !group.querySelector('article.calendar-event:not([hidden])');
        });
        if (cal.empty) cal.empty.hidden = upcoming > 0;
        renderNext(cal, next, now);
    }

    function followToday(cal, now) {
        var today = dayKey(new Date(now));
        if (today === cal.todayKey) {
            cal.dynamicNodes.forEach(function (item) { applyState(item.entry, item.event); });
            return;
        }
        var previousToday = cal.todayKey;
        cal.todayKey = today;
        var nowMonth = monthIndex(new Date(now));
        var gridFocus = false;
        if (nowMonth !== cal.currentMonth) {
            var followed = cal.shownMonth === cal.currentMonth;
            if (followed) cal.shownMonth = nowMonth;
            cal.currentMonth = nowMonth;
            cal.firstMonth = Math.min(cal.firstMonth, nowMonth);
            cal.lastMonth = Math.max(cal.lastMonth, nowMonth);
            var active = document.activeElement;
            gridFocus = followed && Boolean(active && cal.month.contains(active) && active.closest('[data-date]'));
            if (followed && (gridFocus || cal.selectedKey === previousToday)) cal.selectedKey = today;
        }
        renderMonth(cal);
        if (gridFocus) {
            var todayButton = cal.month.querySelector('[data-date="' + today + '"] button');
            if (todayButton) todayButton.focus();
        }
    }

    function update(cal) {
        var now = Date.now();
        refreshYearLabels(cal, now);
        updateEventStates(cal, now);
        followToday(cal, now);
    }

    function init() {
        if (document.getElementById('calendar-unavailable')) return;
        var cal = {
            list: document.getElementById('calendar-events'),
            upcomingList: document.getElementById('calendar-upcoming'),
            nextCard: document.getElementById('calendar-next'),
            month: document.getElementById('calendar-month'),
            title: document.getElementById('calendar-month-title'),
            previousButton: document.getElementById('calendar-month-prev'),
            nextButton: document.getElementById('calendar-month-next'),
            empty: document.getElementById('calendar-empty')
        };
        if (!cal.list || !cal.upcomingList || !cal.nextCard || !cal.month || !cal.title || !cal.previousButton || !cal.nextButton) return;

        var zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
        var timezone = document.getElementById('calendar-timezone');
        if (timezone && zone) timezone.textContent = 'Times in ' + zone + ' (your timezone)';

        cal.events = Array.from(cal.list.querySelectorAll('article.calendar-event')).map(readEvent);
        cal.events.sort(function (a, b) { return a.start - b.start; });
        cal.groups = regroupByLocalMonth(cal.list, cal.events);
        cal.labelYear = new Date(Date.now()).getFullYear();
        showLocalTimes(cal);

        cal.currentMonth = monthIndex(new Date(Date.now()));
        indexDays(cal);
        cal.shownMonth = cal.currentMonth;
        cal.selectedKey = dayKey(new Date(Date.now()));
        cal.todayKey = null;
        cal.dynamicNodes = [];
        cal.dayList = null;

        cal.previousButton.addEventListener('click', function () {
            if (cal.shownMonth > cal.firstMonth) { cal.shownMonth--; renderMonth(cal); }
        });
        cal.nextButton.addEventListener('click', function () {
            if (cal.shownMonth < cal.lastMonth) { cal.shownMonth++; renderMonth(cal); }
        });

        update(cal);
        setInterval(update.bind(null, cal), TICK_MS);
        document.addEventListener('visibilitychange', function () {
            if (document.visibilityState === 'visible') update(cal);
        });
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
