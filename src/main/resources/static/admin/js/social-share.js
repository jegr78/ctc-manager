document.addEventListener('DOMContentLoaded', () => {
    document.querySelectorAll('details.social-share').forEach((kit) => {
        kit.querySelectorAll('.social-preview-hint').forEach((hint) => { hint.hidden = false; });
        kit.addEventListener('toggle', () => {
            if (!kit.open) return;
            kit.querySelectorAll('img[data-src]').forEach((img) => {
                img.src = img.dataset.src;
                img.removeAttribute('data-src');
            });
        });

        const status = kit.querySelector('.social-copy-status');
        kit.querySelectorAll('.social-copy').forEach((button) => {
            if (!navigator.clipboard || !window.isSecureContext) return;
            button.hidden = false;
            button.addEventListener('click', () => {
                const text = document.getElementById(button.dataset.copy).value;
                navigator.clipboard.writeText(text).then(
                    () => { status.textContent = 'Text copied.'; },
                    () => { status.textContent = 'Copying failed. Select the text and copy it by hand.'; });
            });
        });
    });
});
