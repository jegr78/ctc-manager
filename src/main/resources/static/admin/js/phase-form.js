(function () {
    var type = document.getElementById('phaseType');
    var layout = document.getElementById('layout');
    function show(selector, visible) {
        document.querySelectorAll(selector).forEach(function (element) { element.hidden = !visible; });
    }
    function update() {
        var playoff = type.value === 'PLAYOFF';
        var bracketOption = layout.querySelector('option[value="BRACKET"]');
        if (bracketOption) {
            bracketOption.disabled = type.value === 'REGULAR';
            if (playoff && !type.disabled) layout.value = 'BRACKET';
            else if (bracketOption.disabled && layout.value === 'BRACKET') layout.value = 'LEAGUE';
        }
        var bracket = playoff || layout.value === 'BRACKET';
        show('[data-layout-choice]', !playoff);
        show('[data-table-only]', !bracket);
        show('[data-bracket-only]', bracket);
        show('[data-round-legs]', !(type.disabled && bracket));
        show('[data-placement-only]', type.value === 'PLACEMENT');
    }
    type.addEventListener('change', update);
    layout.addEventListener('change', update);
    update();
})();
