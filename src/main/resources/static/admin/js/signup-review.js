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

(function () {
    var people = document.getElementById('signup-people');
    if (!people) return;
    var byHand = ' You can enter the user ID instead.';

    function connect(part) {
        var input = part.querySelector('input');
        var status = part.querySelector('[role="status"]');
        var hits = part.querySelector('[data-member-hits]');
        var userId = part.closest('.signup-person').querySelector('input[name$=".discordUserId"]');
        var latest = 0;

        function hit(member) {
            var name = member.displayName + ' (' + member.username + ')';
            var button = document.createElement('button');
            button.type = 'button';
            button.className = 'btn btn-secondary';
            button.textContent = name;
            button.addEventListener('click', function () {
                userId.value = member.userId;
                hits.replaceChildren();
                status.textContent = 'Linked with ' + name + '.';
                userId.focus();
            });
            var item = document.createElement('li');
            item.append(button);
            return item;
        }

        function show(ok, answer) {
            hits.replaceChildren.apply(hits, answer.members.map(hit));
            if (!ok) status.textContent = answer.message.replace(/\.?$/, '.') + byHand;
            else if (answer.message) status.textContent = answer.message;
            else status.textContent = answer.members.length === 1 ? '1 member found. Choose it.' : answer.members.length + ' members found. Choose one.';
        }

        function search() {
            var ticket = ++latest;
            hits.replaceChildren();
            status.textContent = 'Searching…';
            fetch(people.dataset.memberSearchUrl + '?' + new URLSearchParams({query: input.value}), {headers: {Accept: 'application/json'}})
                .then(function (response) {
                    return response.json().then(function (answer) { if (ticket === latest) show(response.ok, answer); });
                })
                .catch(function () { if (ticket === latest) status.textContent = 'The search failed.' + byHand; });
        }

        part.querySelector('button').addEventListener('click', search);
        input.addEventListener('keydown', function (event) {
            if (event.key !== 'Enter' || event.isComposing) return;
            event.preventDefault();
            search();
        });
        part.hidden = false;
    }

    people.querySelectorAll('[data-member-search]').forEach(connect);
    people.addEventListener('person-added', function (event) { connect(event.target.querySelector('[data-member-search]')); });
})();
