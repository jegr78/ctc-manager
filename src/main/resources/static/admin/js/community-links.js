(function () {
    'use strict';
    var moving = false;
    document.querySelectorAll('.ranking-move-actions form').forEach(function (form) {
        form.addEventListener('submit', function (event) {
            // A second click would answer that the order has changed.
            if (moving) event.preventDefault();
            moving = true;
        });
    });
    window.addEventListener('pageshow', function () { moving = false; });
})();
