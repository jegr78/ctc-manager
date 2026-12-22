(function () {
    var form = document.getElementById('backup-upload');
    if (!form) return;
    var input = document.getElementById('backupZip');
    var button = form.querySelector('button[type="submit"]');
    var status = document.getElementById('backup-upload-status');
    var preview = document.getElementById('backup-preview');

    function report(message, failed) {
        status.textContent = message;
        status.className = failed ? 'field-error' : 'text-dim';
        button.disabled = !failed;
    }

    form.addEventListener('submit', function (event) {
        event.preventDefault();
        var file = input.files[0];
        if (!file) return;
        if (file.size > Number(form.dataset.maxBytes)) {
            report('The archive is larger than the allowed size.', true);
            return;
        }
        report('Uploading ' + file.name + ' ...', false);
        csrfFetch('/admin/backup/import-upload?name=' + encodeURIComponent(file.name), {
            method: 'POST', headers: {'Content-Type': 'application/zip'}, body: file
        }).then(function (response) {
            return response.text().then(function (text) {
                if (response.ok) {
                    preview.action = '/admin/backup/import-preview/' + encodeURIComponent(text);
                    preview.submit();
                } else if (response.status === 422) {
                    window.location.assign('/admin/backup');
                } else {
                    report('The upload failed with status ' + response.status + '.', true);
                }
            });
        }).catch(function () {
            report('The upload was interrupted. Check the connection and try again.', true);
        });
    });
})();
