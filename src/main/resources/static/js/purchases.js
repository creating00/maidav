(() => {
    'use strict';
    const form = document.getElementById('purchase-form');
    if (!form) return;
    const items = document.getElementById('purchase-items');
    const add = document.getElementById('add-purchase-item');
    const totalOutput = document.getElementById('purchase-total');
    const condition = document.getElementById('deferredKind');
    const purchaseDate = document.getElementById('purchaseDate');
    const dueOn = document.getElementById('dueOn');
    const creditShortcuts = document.getElementById('supplier-credit-shortcuts');
    const prototype = items.firstElementChild.cloneNode(true);
    const money = cents => new Intl.NumberFormat('es-AR', { style: 'currency', currency: 'ARS' }).format(Number(cents) / 100);

    function cents(value) {
        if (!/^\d{1,10}(\.\d{1,2})?$/.test(value)) return 0n;
        const [whole, decimal = ''] = value.split('.');
        return BigInt(whole) * 100n + BigInt(decimal.padEnd(2, '0'));
    }

    function subtotal(row) {
        const quantity = row.querySelector('[data-field="quantity"]').value;
        const price = row.querySelector('[data-field="unitPrice"]').value;
        return /^\d{1,10}$/.test(quantity) ? BigInt(quantity) * cents(price) : 0n;
    }

    function reviewCost(row) {
        const panel = row.querySelector('[data-cost-review]');
        const snapshot = row.querySelector('[data-field="productId"]').selectedOptions[0]?.dataset.priceSnapshot ?? '';
        const [oldCost, wholesale, retail, vat] = snapshot.split('|').map(cents);
        const newCost = cents(row.querySelector('[data-field="unitPrice"]').value);
        const visible = Boolean(snapshot && newCost > 0n && newCost !== oldCost);
        const decision = panel.querySelector('[data-field="costDecision"]');
        panel.hidden = !visible;
        panel.querySelector('[data-field="catalogPriceSnapshot"]').value = snapshot;
        if (decision) {
            const reviewKey = visible ? snapshot + ':' + newCost : '';
            if (decision.dataset.reviewKey !== reviewKey) decision.value = '';
            decision.dataset.reviewKey = reviewKey;
            decision.disabled = !visible;
            decision.required = visible;
            decision.options[3].disabled = !oldCost;
        }
        if (!visible) return;
        const withVat = net => money((net * (10000n + vat) + 5000n) / 10000n);
        const scaled = net => (net * newCost * 2n + oldCost) / (oldCost * 2n);
        const margin = retail > 0n ? ` Margen minorista estimado al mantener el precio: ${(Number(retail - newCost) / Number(retail) * 100).toLocaleString('es-AR', {maximumFractionDigits: 1})}%.` : '';
        panel.querySelector('[data-cost-change]').textContent =
            `Costo vigente ${money(oldCost)}. Precio unitario de esta compra ${money(newCost)}.${margin}`;
        panel.querySelector('[data-price-change]').textContent =
            `Precios vigentes con IVA: minorista ${withVat(retail)}, mayorista ${withVat(wholesale)}.` +
            (decision && oldCost ? ` Si recalculás: minorista ${withVat(scaled(retail))}, mayorista ${withVat(scaled(wholesale))}.` : '');
    }

    function refresh() {
        let total = 0n;
        const rows = [...items.children];
        rows.forEach((row, index) => {
            row.querySelectorAll('[data-field]').forEach(input => {
                input.name = `items[${index}].${input.dataset.field}`;
                input.id = `purchase-${input.dataset.field}-${index}`;
                if (input.previousElementSibling?.matches('label')) input.previousElementSibling.htmlFor = input.id;
            });
            const line = subtotal(row);
            row.querySelector('[data-subtotal]').textContent = money(line);
            row.querySelector('[data-remove]').disabled = rows.length === 1;
            reviewCost(row);
            total += line;
        });
        totalOutput.textContent = money(total);
        add.disabled = rows.length >= 100;
        form.dispatchEvent(new Event('purchase:rows-changed'));
    }

    add.addEventListener('click', () => {
        if (items.children.length >= 100) return;
        const row = prototype.cloneNode(true);
        row.querySelectorAll('[data-field]').forEach(input => { input.value = ''; });
        items.append(row);
        refresh();
        row.querySelector('.product-combobox__input').focus();
    });
    form.addEventListener('purchase:add-product', event => {
        const productId = String(event.detail.productId);
        const existing = [...items.children].find(row => row.querySelector('select').value === productId);
        if (existing) {
            const quantity = existing.querySelector('[data-field="quantity"]');
            if (Number(quantity.value) >= 2147483647) return;
            quantity.value = String(Math.max(1, Number(quantity.value) || 1) + 1);
        } else {
            let row = [...items.children].find(row => !row.querySelector('select').value);
            if (!row) {
                if (items.children.length >= 100) return;
                row = prototype.cloneNode(true);
                row.querySelectorAll('[data-field]').forEach(input => { input.value = ''; });
                items.append(row);
            }
            row.querySelector('select').value = productId;
            row.querySelector('[data-field="quantity"]').value = '1';
            row.querySelector('select').dispatchEvent(new Event('change', { bubbles: true }));
        }
        refresh();
        event.detail.added = true;
    });
    items.addEventListener('change', event => {
        if (event.target.dataset.field !== 'productId') return;
        const row = event.target.closest('.purchase-item');
        const selected = event.target.selectedOptions[0];
        row.querySelector('[data-field="unitPrice"]').value = selected?.value ? selected.dataset.cost : '';
        if (!row.querySelector('[data-field="quantity"]').value) row.querySelector('[data-field="quantity"]').value = '1';
        refresh();
    });
    items.addEventListener('input', refresh);
    items.addEventListener('click', event => {
        const remove = event.target.closest('[data-remove]');
        if (!remove || items.children.length <= 1) return;
        remove.closest('.purchase-item').remove();
        refresh();
        add.focus();
    });
    form.addEventListener('submit', () => {
        const submit = form.querySelector('[type="submit"]');
        submit.disabled = true;
        submit.textContent = 'Registrando compra…';
    });
    window.addEventListener('pageshow', () => {
        const submit = form.querySelector('[type="submit"]');
        submit.disabled = !prototype.querySelector('select option[value]:not([value=""])');
        submit.textContent = 'Registrar compra y sumar stock';
    });
    function refreshPayment() {
        const deferred = Boolean(condition.value);
        document.getElementById('immediate-purchase-payment').hidden = deferred;
        document.getElementById('deferred-purchase-payment').hidden = !deferred;
        const method = document.getElementById('paymentMethod');
        method.disabled = deferred;
        method.required = !deferred;
        dueOn.disabled = !deferred;
        dueOn.required = deferred;
        dueOn.min = purchaseDate.value;
        document.getElementById('providerId').required = deferred;
        creditShortcuts.hidden = condition.value !== 'SUPPLIER_CREDIT';
    }
    creditShortcuts.addEventListener('click', event => {
        const button = event.target.closest('[data-credit-days]');
        if (!button || !purchaseDate.value) return;
        const date = new Date(purchaseDate.value + 'T00:00:00Z');
        date.setUTCDate(date.getUTCDate() + Number(button.dataset.creditDays));
        dueOn.value = date.toISOString().slice(0, 10);
    });
    condition.addEventListener('change', refreshPayment);
    purchaseDate.addEventListener('change', refreshPayment);
    refreshPayment();
    refresh();
})();
