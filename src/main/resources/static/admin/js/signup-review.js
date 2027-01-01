(function () {
    var choice = document.getElementById('teamChoice');
    if (!choice) return;

    function show(selector, visible) {
        document.querySelectorAll(selector).forEach(function (part) { part.hidden = !visible; });
    }

    function update() {
        show('[data-new-team]', choice.value === 'new');
        show('[data-known-team]', choice.value !== '' && choice.value !== 'new');
    }

    choice.addEventListener('change', update);
    window.addEventListener('pageshow', update);
    update();
})();
