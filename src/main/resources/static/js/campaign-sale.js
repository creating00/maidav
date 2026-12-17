(() => {
    'use strict';
    const form = document.getElementById('campaign-sale'); if (!form) return;
    const choice = document.getElementById('plan-choice'), quantity = document.getElementById('plan-quantity'), method = document.getElementById('plan-method');
    const due = document.getElementById('plan-due');
    const cents = text => { const [whole, decimal = ''] = String(text).split('.'); return BigInt(whole) * 100n + BigInt(decimal.padEnd(2, '0')); };
    const money = value => new Intl.NumberFormat('es-AR', {style: 'currency', currency: 'ARS'}).format(Number(value) / 100);
    function refresh() {
        const plan = choice.selectedOptions[0]; if (!plan) return;
        const frequency = plan.dataset.frequency || '', count = Number(plan.dataset.count);
        const financed = frequency !== '', qty = BigInt(/^\d+$/.test(quantity.value) ? quantity.value : '0');
        const cash = cents(plan.dataset.cash), transfer = cents(plan.dataset.transfer);
        const unit = (financed || method.value !== 'CASH' ? transfer : cash) * BigInt(count);
        document.getElementById('plan-payment-type').value = financed ? 'CREDIT' : 'CASH';
        document.getElementById('plan-frequency').value = frequency; document.getElementById('plan-frequency').disabled = !financed;
        document.getElementById('plan-count').value = count; document.getElementById('plan-count').disabled = !financed;
        document.getElementById('plan-unit-price').value = (Number(unit) / 100).toFixed(2);
        document.getElementById('plan-method-field').hidden = financed; method.disabled = financed;
        document.getElementById('plan-due-field').hidden = !financed; due.disabled = !financed; due.required = financed;
        document.getElementById('plan-summary').textContent = financed ? `${count} cuotas de ${money(transfer * qty)} · ${frequency === 'DAILY' ? 'Diarias' : frequency === 'WEEKLY' ? 'Semanales' : 'Mensuales'}` : `Pago único por ${method.selectedOptions[0].textContent.toLowerCase()}`;
        document.getElementById('plan-cash-summary').textContent = financed && frequency !== 'DAILY' ? `Efectivo en término: ${money(cash * qty)} por cuota. Total con todas las cuotas bonificadas: ${money(cash * qty * BigInt(count))}.` : financed ? 'Plan diario sin beneficio por pago en efectivo.' : '';
        document.getElementById('plan-total').textContent = 'Total de la venta: ' + money(unit * qty);
    }
    form.addEventListener('input', refresh); form.addEventListener('change', refresh);
    form.addEventListener('submit', () => { refresh(); });
    refresh();
})();
