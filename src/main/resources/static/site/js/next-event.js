(function () {
    'use strict';
    var strip = document.getElementById('next-event');
    var list = document.getElementById('next-event-list');
    if (!strip || !list) return;

    var localTimes = window.ctcLocalTimes;
    var calendarEvents = window.ctcCalendarEvents;
    var month = new Intl.DateTimeFormat(undefined, {month: 'short'});
    var days = new Intl.DateTimeFormat(undefined, {weekday: 'short', day: 'numeric', month: 'long', year: 'numeric'});

    function show(part, text) { document.getElementById('next-event-' + part).textContent = text; }

    function timeText(event) {
        if (!event.allDay) return localTimes.longDay.format(event.firstDay) + ', ' + localTimes.timeOnly.format(new Date(event.start));
        return event.lastDay > event.firstDay ? days.formatRange(event.firstDay, event.lastDay) : localTimes.longDay.format(event.firstDay);
    }

    function amount(number, unit) { return number + ' ' + unit + (number === 1 ? '' : 's'); }

    function calendarDays(from, to) {
        return Math.round((Date.UTC(to.getFullYear(), to.getMonth(), to.getDate())
            - Date.UTC(from.getFullYear(), from.getMonth(), from.getDate())) / 86400000);
    }

    function countdown(event, now) {
        if (event.live) return 'Live now';
        if (event.allDay) return 'in ' + amount(calendarDays(new Date(now), event.firstDay), 'day');
        var minutes = Math.ceil((event.start - now) / 60000);
        if (minutes >= 1440) return 'in ' + amount(Math.floor(minutes / 1440), 'day');
        var hours = Math.floor(minutes / 60);
        var rest = minutes % 60;
        return 'in ' + [hours ? amount(hours, 'hour') : '', rest ? amount(rest, 'minute') : ''].filter(Boolean).join(' ');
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
        strip.hidden = !event;
        if (!event) return;
        show('day', String(event.firstDay.getDate()));
        show('month', month.format(event.firstDay));
        show('title', event.title);
        show('time', timeText(event));
        document.getElementById('next-event-time').dateTime = event.datetime;
        show('countdown', countdown(event, now));
        document.getElementById('next-event-countdown').hidden = false;
    });
})();
