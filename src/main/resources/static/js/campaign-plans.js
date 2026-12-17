(() => {
    'use strict';
    const refs = [...document.querySelectorAll('#campaign-reference-plans span')].map(node => ({...node.dataset}));
    const money = value => new Intl.NumberFormat('es-AR', {style: 'currency', currency: 'ARS'}).format(Number(value) / 100);
    function units(value, scale) {
        const text = String(value || '');
        if (!new RegExp('^\\d{1,10}(\\.\\d{1,' + scale + '})?$').test(text)) return 0n;
        const [whole, part = ''] = text.split('.');
        return BigInt(whole) * (10n ** BigInt(scale)) + BigInt(part.padEnd(scale, '0'));
    }
    const rounded = (num, den = 1n) => (num + den * 5000n - 1n) / (den * 5000n) * 5000n;
    const transfer = cash => rounded(cash * 126n, 100n);
    const field = (row, name) => row.querySelector('[data-plan-field="' + name + '"]');
    function createRow(data = {}) {
        const row = document.createElement('tr'); row.dataset.planRow = '';
        // Static structure only; all configurable labels and values are assigned as properties.
        row.innerHTML = '<td><input data-plan-field="name" aria-label="Nombre del plan" maxlength="100"><input data-plan-field="reference" type="hidden"></td><td data-plan-normal class="campaign-normal"></td>' +
            '<td><select data-plan-field="frequency" aria-label="Frecuencia"><option value="">Pago único</option><option value="DAILY">Diaria</option><option value="WEEKLY">Semanal</option><option value="MONTHLY">Mensual</option></select></td>' +
            '<td><input data-plan-field="installmentCount" type="number" min="1" max="365" step="1" aria-label="Cantidad de cuotas"></td>' +
            '<td><input data-plan-field="multiplier" type="number" min="0.0001" max="9999.9999" step="0.0001" aria-label="Multiplicador"></td><td data-plan-result class="campaign-proposed"></td><td><button type="button" data-remove-plan class="purchase-remove">Quitar plan</button></td>';
        for (const [key, value] of Object.entries({name: 'Plan personalizado', reference: '', frequency: 'MONTHLY', installmentCount: 3, multiplier: '1.8', ...data})) field(row, key).value = value;
        return row;
    }
    function textCell(cell, lines) {
        cell.replaceChildren();
        lines.forEach((line, i) => { const node = document.createElement(i === 0 ? 'strong' : 'small'); node.textContent = line; cell.append(node); });
    }
    function refresh(item, index) {
        const enabled = item.querySelector('[data-field="planned"]'); enabled.value = 'true';
        const panel = item.querySelector('[data-planner]'); panel.hidden = !enabled.checked;
        item.classList.toggle('campaign-planned', enabled.checked);
        const product = item.querySelector('[data-field="productId"]').selectedOptions[0];
        const baseInput = item.querySelector('[data-field="simulationBase"]');
        const legacyValue = item.querySelector('[data-field="discountValue"]');
        const legacyMode = item.querySelector('[data-field="discountMode"]');
        [legacyValue, legacyMode].forEach(control => { control.disabled = enabled.checked; control.parentElement.hidden = enabled.checked; });
        legacyValue.required = !enabled.checked;
        item.querySelector('.campaign-price-preview').hidden = enabled.checked;
        baseInput.disabled = !enabled.checked; baseInput.required = enabled.checked;
        const rawBase = units(product?.dataset.base || '0', 6);
        const realBase = (rawBase + 5000n) / 10000n;
        panel.querySelector('[data-real-base]').textContent = money(realBase);
        panel.querySelector('[data-real-cost]').textContent = money(units(product?.dataset.cost, 2));
        if (item.dataset.simProduct !== product?.value) {
            if (item.dataset.simProduct !== undefined || !baseInput.value) baseInput.value = (Number(realBase) / 100).toFixed(2);
            item.dataset.simProduct = product?.value || '';
        }
        const body = panel.querySelector('[data-plan-rows]');
        if (enabled.checked && !body.children.length) refs.forEach(ref => body.append(createRow({name: ref.name, reference: ref.key, frequency: ref.frequency || '', installmentCount: ref.count, multiplier: ref.multiplier})));
        const base = units(baseInput.value, 2);
        let cashPlans = 0, above = false;
        [...body.children].forEach((row, planIndex) => {
            row.querySelectorAll('[data-plan-field]').forEach(control => {
                control.name = `items[${index}].plans[${planIndex}].${control.dataset.planField}`;
                control.disabled = !enabled.checked;
                control.required = enabled.checked && control.type !== 'hidden' && control.tagName !== 'SELECT';
            });
            const freq = field(row, 'frequency').value;
            const countInput = field(row, 'installmentCount');
            countInput.readOnly = freq === ''; if (!freq) { countInput.value = '1'; cashPlans++; }
            const count = Number(countInput.value), mult = units(field(row, 'multiplier').value, 4);
            const valid = base > 0n && mult > 0n && Number.isInteger(count) && count >= 1 && count <= 365;
            const cash = valid ? rounded(base * mult, 10000n * BigInt(count)) : 0n;
            const bank = transfer(cash), total = bank * BigInt(valid ? count : 0);
            field(row, 'multiplier').setCustomValidity(valid && total > 999999999999n ? 'El total supera el importe permitido' : '');
            textCell(row.querySelector('[data-plan-result]'), freq === 'DAILY'
                ? [count + ' × ' + money(bank), 'Total: ' + money(total), 'Diario: sin beneficio por efectivo']
                : [count + ' × ' + money(cash) + ' efectivo', count + ' × ' + money(bank) + ' transferencia / débito', 'Total efectivo: ' + money(cash * BigInt(valid ? count : 0)), 'Total transferencia: ' + money(total)]);
            const ref = refs.find(ref => ref.key === field(row, 'reference').value);
            if (ref) {
                const normalCount = BigInt(ref.count), normalMult = units(ref.multiplier, 4), surcharge = units(ref.surcharge, 4);
                const normalBank = ref.frequency ? rounded(rawBase * normalMult * surcharge, 1000000000000n * normalCount) : rounded(rawBase * units(ref.debit, 4), 100000000n);
                const normalCash = ref.frequency ? rounded(normalBank * 10000n, surcharge) : rounded(rawBase * normalMult, 100000000n);
                const difference = (freq === 'DAILY' ? total - normalBank * normalCount : cash * BigInt(valid ? count : 0) - normalCash * normalCount);
                textCell(row.querySelector('[data-plan-normal]'), [ref.name, ref.count + ' × ' + money(ref.frequency === 'DAILY' ? normalBank : normalCash), 'Transferencia: ' + money(normalBank), 'Total: ' + money((ref.frequency === 'DAILY' ? normalBank : normalCash) * normalCount), (difference > 0n ? 'Sube ' : difference < 0n ? 'Baja ' : 'Sin diferencia ') + money(difference < 0n ? -difference : difference)]);
                above ||= difference > 0n;
            } else textCell(row.querySelector('[data-plan-normal]'), ['Plan nuevo', 'Sin referencia equivalente']);
        });
        enabled.setCustomValidity(enabled.checked && cashPlans !== 1 ? 'Debe existir exactamente un plan de pago único' : '');
        panel.querySelector('[data-add-plan]').disabled = body.children.length >= 20;
        panel.querySelector('[data-plan-warning]').textContent = above ? 'Revisá la comparación: hay planes cuyo total supera al normal. Se guardarán los importes mostrados.' : '';
    }
    function click(event) {
        const item = event.target.closest('.campaign-item'); if (!item) return;
        if (event.target.closest('[data-add-plan]') && item.querySelector('[data-plan-rows]').children.length < 20) item.querySelector('[data-plan-rows]').append(createRow());
        if (event.target.closest('[data-remove-plan]')) event.target.closest('[data-plan-row]').remove();
    }
    window.CampaignPlanner = {refresh, click};
})();
