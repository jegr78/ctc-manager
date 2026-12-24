(function () {
    function announce() {
        var announcer = document.querySelector('.catalog-gallery [data-gallery-announcer]');
        var message = document.querySelector('.catalog-gallery [role=status], .catalog-gallery [role=alert]');
        if (announcer && message) announcer.textContent = message.textContent;
    }

    function restoreFocus() {
        var target = window.location.hash.slice(1);
        var upload = document.querySelector('.catalog-gallery .gallery-upload input[type=file]');
        if (/^(car|track)-images$/.test(target)) {
            if (upload) upload.focus();
            return;
        }
        if (!/^image-[0-9a-f-]+-(up|down)$/.test(target)) return;
        var control = document.getElementById(target);
        if (control && control.disabled) {
            var item = control.closest('.gallery-item');
            control = item ? item.querySelector('.gallery-actions button:not([disabled])') : null;
        }
        if (!control) control = upload;
        if (control) control.focus();
    }
    // The browser may process the URL fragment, which clears the focus, only in the next frame.
    function afterLoad() {
        restoreFocus();
        announce();
    }
    if (document.readyState === 'complete') requestAnimationFrame(afterLoad);
    else window.addEventListener('load', function () { requestAnimationFrame(afterLoad); });
})();
