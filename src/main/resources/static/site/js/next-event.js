(function () {
    'use strict';
    var section = document.getElementById('next-event');
    var list = document.getElementById('next-event-list');
    if (!section || !list) return;

    var localTimes = window.ctcLocalTimes;
    var calendarEvents = window.ctcCalendarEvents;
    var month = new Intl.DateTimeFormat(undefined, {month: 'short'});
    var days = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'long', year: 'numeric'});
    var timeWithZone = new Intl.DateTimeFormat(undefined, {hour: '2-digit', minute: '2-digit', timeZoneName: 'short'});

    function show(part, text) { document.getElementById('next-event-' + part).textContent = text; }

    function timeText(event) {
        var severalDays = event.lastDay > event.firstDay;
        if (event.allDay) {
            if (!severalDays) return localTimes.longDay.format(event.firstDay);
            return days.formatRange ? days.formatRange(event.firstDay, event.lastDay)
                : days.format(event.firstDay) + ' – ' + days.format(event.lastDay);
        }
        var start = new Date(event.start);
        var end = new Date(event.end);
        if (!severalDays) return localTimes.longDay.format(start) + ', ' + timeWithZone.format(start);
        return days.format(start) + ', ' + timeWithZone.format(start) + ' – ' + days.format(end) + ', ' + timeWithZone.format(end);
    }

    function amount(number, unit) { return number + ' ' + unit + (number === 1 ? '' : 's'); }

    function calendarDays(from, to) {
        return Math.round((Date.UTC(to.getFullYear(), to.getMonth(), to.getDate())
            - Date.UTC(from.getFullYear(), from.getMonth(), from.getDate())) / 86400000);
    }

    function amounts(first, firstUnit, second, secondUnit) {
        return 'in ' + [first ? amount(first, firstUnit) : '', second ? amount(second, secondUnit) : ''].filter(Boolean).join(' ');
    }

    function countdown(event, now) {
        if (event.live) return 'Live now';
        if (event.allDay) return 'in ' + amount(calendarDays(new Date(now), event.firstDay), 'day');
        var minutes = Math.ceil((event.start - now) / 60000);
        if (minutes >= 2880) return 'in ' + amount(Math.floor(minutes / 1440), 'day');
        if (minutes >= 1440) return amounts(1, 'day', Math.floor((minutes - 1440) / 60), 'hour');
        return amounts(Math.floor(minutes / 60), 'hour', minutes % 60, 'minute');
    }

    var events = calendarEvents.sort(Array.from(list.content.children).map(function (row) {
        var event = calendarEvents.read(row);
        event.title = row.textContent;
        event.datetime = row.dataset.startDate || row.dataset.start;
        return event;
    }));

    calendarEvents.follow(function () {
        var now = Date.now();
        var event = calendarEvents.next(events, now);
        if (!event) {
            section.hidden = true;
            return;
        }
        var texts = {day: String(event.firstDay.getDate()), month: month.format(event.firstDay), title: event.title,
            time: timeText(event), countdown: countdown(event, now)};
        Object.keys(texts).forEach(function (part) { show(part, texts[part]); });
        document.getElementById('next-event-time').dateTime = event.datetime;
        document.getElementById('next-event-countdown').hidden = false;
        section.hidden = false;
    });
})();
