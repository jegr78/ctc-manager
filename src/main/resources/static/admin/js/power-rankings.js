(function () {
    const list = document.getElementById('teamList');
    if (!list) return;
    const status = document.getElementById('ranking-status');
    const reset = document.querySelector('[data-reset-ranking]');
    const form = document.getElementById('rankingForm');
    const saveState = document.getElementById('ranking-save-state');
    let draggedItem = null;
    let submittedState = currentState();

    document.querySelectorAll('[data-ranking-instructions]').forEach(function (element) { element.hidden = false; });
    reset.hidden = false;
    Array.from(list.children).forEach(function (item) { item.draggable = true; });

    function ratingField(item) { return item.querySelector('[data-rating]'); }

    function rating(item) { return ratingField(item).value === '' ? -1 : Number(ratingField(item).value); }

    list.addEventListener('focusin', function (event) {
        if (event.target.matches('[data-rating]')) event.target.closest('.ranking-item').draggable = false;
    });
    list.addEventListener('focusout', function (event) {
        if (event.target.matches('[data-rating]')) event.target.closest('.ranking-item').draggable = true;
    });

    function currentState() {
        return JSON.stringify([form.elements.subtitle.value, Array.from(form.querySelectorAll('[name=teamIds], [data-rating]')).map(function (field) { return field.value; })]);
    }

    form.addEventListener('submit', function (event) {
        submittedState = currentState();
        if (event.submitter && event.submitter.hasAttribute('data-download-ranking')) saveState.textContent = 'These rankings are saved with the download.';
    });
    window.addEventListener('beforeunload', function (event) {
        if (currentState() !== submittedState) event.preventDefault();
    });

    function updateRanks() {
        const items = Array.from(list.children);
        items.forEach(function (item, index) {
            item.querySelector('.ranking-rank').textContent = index + 1;
            item.querySelector('[data-rank-up]').disabled = index === 0;
            item.querySelector('[data-rank-down]').disabled = index === items.length - 1;
        });
    }

    function announce(item) {
        const position = Array.from(list.children).indexOf(item) + 1;
        status.textContent = item.dataset.teamName + ' moved to position ' + position + ' of ' + list.children.length + '.';
    }

    list.addEventListener('click', function (event) {
        const button = event.target.closest('[data-rank-up], [data-rank-down]');
        if (!button || button.disabled) return;
        const item = button.closest('.ranking-item');
        const movingUp = button.hasAttribute('data-rank-up');
        const neighbour = movingUp ? item.previousElementSibling : item.nextElementSibling;
        if (!neighbour) return;
        if (movingUp) list.insertBefore(item, neighbour);
        else list.insertBefore(neighbour, item);
        updateRanks();
        announce(item);
        const focusTarget = button.disabled ? item.querySelector(movingUp ? '[data-rank-down]' : '[data-rank-up]') : button;
        focusTarget.focus();
    });

    reset.addEventListener('click', function () {
        Array.from(list.children)
            .sort(function (first, second) { return rating(second) - rating(first) || first.dataset.teamName.localeCompare(second.dataset.teamName); })
            .forEach(function (item) { list.appendChild(item); });
        updateRanks();
        status.textContent = 'Sorted by rating.';
        reset.focus();
    });

    list.addEventListener('dragstart', function (event) {
        const item = event.target.closest('.ranking-item');
        if (!item) return;
        draggedItem = item;
        item.classList.add('dragging');
        event.dataTransfer.effectAllowed = 'move';
        event.dataTransfer.setData('text/plain', item.dataset.teamId);
    });

    list.addEventListener('dragover', function (event) {
        if (!draggedItem) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = 'move';
        const target = event.target.closest('.ranking-item');
        if (!target || target === draggedItem) return;
        list.querySelectorAll('.drag-over').forEach(function (item) { item.classList.remove('drag-over'); });
        target.classList.add('drag-over');
        const bounds = target.getBoundingClientRect();
        list.insertBefore(draggedItem, event.clientY < bounds.top + bounds.height / 2 ? target : target.nextSibling);
        updateRanks();
    });

    list.addEventListener('drop', function (event) { if (draggedItem) event.preventDefault(); });
    list.addEventListener('dragend', function () {
        if (!draggedItem) return;
        draggedItem.classList.remove('dragging');
        list.querySelectorAll('.drag-over').forEach(function (item) { item.classList.remove('drag-over'); });
        updateRanks();
        announce(draggedItem);
        draggedItem = null;
    });
    updateRanks();
})();
