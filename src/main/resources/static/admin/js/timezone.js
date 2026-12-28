/**
 * Race start times are stored in UTC. This script shows them in the browser's
 * time zone and submits datetime-local inputs as UTC, leaving the visible value untouched.
 */
(function() {
    function pad(value) {
        return value.toString().padStart(2, '0');
    }

    function formatLocal(date) {
        return pad(date.getDate()) + '.' + pad(date.getMonth() + 1) + '.' + date.getFullYear()
            + ' ' + pad(date.getHours()) + ':' + pad(date.getMinutes());
    }

    function toInputValue(date) {
        return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
            + 'T' + pad(date.getHours()) + ':' + pad(date.getMinutes());
    }

    function toUtcValue(date) {
        return date.getUTCFullYear() + '-' + pad(date.getUTCMonth() + 1) + '-' + pad(date.getUTCDate())
            + 'T' + pad(date.getUTCHours()) + ':' + pad(date.getUTCMinutes());
    }

    document.querySelectorAll('[data-utc-time]:not(input)').forEach(function(el) {
        var iso = el.getAttribute('data-utc-time');
        if (iso) el.textContent = formatLocal(new Date(iso));
    });

    document.querySelectorAll('.utc-time-input').forEach(function(input) {
        var iso = input.getAttribute('data-utc-time');
        if (iso) input.value = toInputValue(new Date(iso));
    });

    document.querySelectorAll('form').forEach(function(form) {
        var inputs = form.querySelectorAll('.utc-time-input');
        if (inputs.length === 0) return;

        form.addEventListener('formdata', function(event) {
            inputs.forEach(function(input) {
                if (!input.value) return;
                var iso = input.getAttribute('data-utc-time');
                var stored = iso ? new Date(iso) : null;
                // In autumn one local time stands for two instants, so an unchanged input sends the stored one.
                var localDate = stored && toInputValue(stored) === input.value ? stored : new Date(input.value);
                // Keep rejected text intact so the server can report it without inventing a date.
                if (Number.isNaN(localDate.getTime())) return;
                event.formData.set(input.name, toUtcValue(localDate));
            });
        });
    });
})();
