document.addEventListener('DOMContentLoaded', () => {
    const status = document.querySelector('.share-status');
    const say = (text) => { if (status) status.textContent = text; };

    document.querySelectorAll('.share-native').forEach((button) => {
        if (!navigator.share) return;
        button.hidden = false;
        button.addEventListener('click', () => {
            navigator.share({ title: button.dataset.shareTitle, url: button.dataset.shareUrl })
                .catch(() => {});
        });
    });

    document.querySelectorAll('.share-copy').forEach((button) => {
        if (!navigator.clipboard || !window.isSecureContext) return;
        button.hidden = false;
        button.addEventListener('click', () => {
            navigator.clipboard.writeText(button.dataset.shareUrl)
                .then(() => {
                    say('Link copied.');
                    button.classList.add('is-copied');
                    setTimeout(() => button.classList.remove('is-copied'), 2000);
                }, () => say('Copying failed. Copy the address from the browser bar.'));
        });
    });
});
