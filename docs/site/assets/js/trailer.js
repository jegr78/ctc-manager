(function () {
    'use strict';
    const player = 'https://www.youtube-nocookie.com';
    const place = document.getElementById('hero-trailer');
    if (!place) return;
    // Only the sandboxed preview has the origin "null", and it blocks YouTube.
    if (window.origin === 'null') {
        document.getElementById('trailer-hint').hidden = false;
        return;
    }
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches || navigator.connection?.saveData) return;

    function show() {
        const video = place.dataset.video;
        const background = place.parentElement;
        const settings = new URLSearchParams({autoplay: 1, mute: 1, controls: 0, loop: 1, playlist: video, rel: 0,
            playsinline: 1, disablekb: 1, fs: 0, iv_load_policy: 3, enablejsapi: 1});
        const frame = document.createElement('iframe');
        frame.title = 'Channel trailer';
        frame.allow = 'autoplay; encrypted-media';
        frame.tabIndex = -1;
        frame.src = player + '/embed/' + video + '?' + settings;

        // The player reports its state only to a page that asks, and hears the question only once it is ready.
        const asking = setInterval(function () { frame.contentWindow?.postMessage('{"event":"listening"}', player); }, 500);
        window.addEventListener('message', function onMessage(message) {
            if (message.source !== frame.contentWindow || message.origin !== player || !isPlaying(message.data)) return;
            clearInterval(asking);
            window.removeEventListener('message', onMessage);
            // YouTube shows its title and buttons for the first moments.
            setTimeout(function () { background.classList.add('is-playing'); }, 3500);
        });
        place.replaceWith(frame);
    }

    function isPlaying(data) {
        try {
            return JSON.parse(data).info?.playerState === 1;
        } catch {
            return false;
        }
    }

    if (document.readyState === 'complete') show();
    else window.addEventListener('load', show);
})();
