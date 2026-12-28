(function () {
    'use strict';
    var TICK_MS = 60000;

    function localDate(text) {
        var parts = text.split('-').map(Number);
        return new Date(parts[0], parts[1] - 1, parts[2]);
    }
    function startOfDay(date) { return new Date(date.getFullYear(), date.getMonth(), date.getDate()); }
    function addDays(date, days) { return new Date(date.getFullYear(), date.getMonth(), date.getDate() + days); }

    /** The times of an element with event data; all-day events run from local midnight to local midnight. */
    function read(element) {
        var data = element.dataset;
        if (data.allDay === 'true') {
            var first = localDate(data.startDate);
            var end = localDate(data.endDate);
            return {allDay: true, start: first.getTime(), end: end.getTime(), firstDay: first,
                lastDay: new Date(Math.max(first.getTime(), addDays(end, -1).getTime()))};
        }
        var start = Date.parse(data.start);
        var until = Date.parse(data.end);
        return {allDay: false, start: start, end: until, firstDay: startOfDay(new Date(start)),
            lastDay: startOfDay(new Date(Math.max(start, until - 1)))};
    }

    function sort(events) {
        return events.sort(function (a, b) { return a.start - b.start; });
    }

    /** Marks every event as past or live and returns the first one that has not ended, or null. */
    function next(events, now) {
        events.forEach(function (event) {
            event.past = event.end <= now;
            event.live = !event.past && event.start <= now;
        });
        return events.find(function (event) { return !event.past; }) || null;
    }

    /** Runs the update now, every minute and whenever the page becomes visible again. */
    function follow(update) {
        update();
        setInterval(update, TICK_MS);
        document.addEventListener('visibilitychange', function () {
            if (document.visibilityState === 'visible') update();
        });
    }

    window.ctcCalendarEvents = {localDate: localDate, addDays: addDays, read: read, sort: sort, next: next, follow: follow};
})();
