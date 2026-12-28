(function () {
    'use strict';
    function formatter(options) { return new Intl.DateTimeFormat(undefined, options); }

    var zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    var formats = {
        timeOnly: formatter({hour: '2-digit', minute: '2-digit'}),
        dateTimeThisYear: formatter({weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'}),
        dateTime: formatter({weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit'}),
        day: formatter({weekday: 'short', day: 'numeric', month: 'short', year: 'numeric'}),
        longDay: formatter({weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'})
    };
    window.ctcLocalTimes = formats;

    document.querySelectorAll('time[data-local]').forEach(function (time) {
        time.textContent = formats[time.dataset.local].format(new Date(time.dateTime));
    });
    document.querySelectorAll('.matchday-link-until').forEach(function (until) {
        var first = until.parentElement.querySelector('time');
        until.hidden = until.querySelector('time').textContent === first.textContent;
    });
    if (zone) document.querySelectorAll('[data-timezone-note]').forEach(function (note) {
        note.textContent = 'Times in ' + zone + ' (your timezone)';
    });
})();
