(() => {
    const players = [...document.querySelectorAll('.music-player')];
    players.forEach(player => player.addEventListener('play', () =>
        players.filter(other => other !== player).forEach(other => other.pause())));
})();
