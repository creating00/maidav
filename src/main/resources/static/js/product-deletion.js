(() => {
    const dialog = document.getElementById('productDeleteDialog');
    const form = dialog.querySelector('form');
    const reason = document.getElementById('productDeleteReason');
    const submitButton = form.querySelector('button[type="submit"]');

    document.querySelectorAll('button[data-delete-url]').forEach(button => {
        button.addEventListener('click', () => {
            form.reset();
            reason.setCustomValidity('');
            submitButton.disabled = false;
            form.action = button.dataset.deleteUrl;
            document.getElementById('productDeleteCode').textContent = button.dataset.productCode;
            document.getElementById('productDeleteName').textContent = button.dataset.productDescription;
            dialog.showModal();
        });
    });

    document.getElementById('cancelProductDelete').addEventListener('click', () => dialog.close());
    reason.addEventListener('input', () => reason.setCustomValidity(''));
    form.addEventListener('submit', event => {
        if (!reason.value.trim()) {
            event.preventDefault();
            reason.setCustomValidity('Ingresá el motivo de la baja.');
            reason.reportValidity();
            return;
        }
        submitButton.disabled = true;
    });
})();
