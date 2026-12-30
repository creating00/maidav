(() => {
    const filters = document.getElementById('catalog-price-filters');
    const age = document.getElementById('price-age-days');
    filters?.querySelectorAll('[data-price-days]').forEach(button => {
        button.addEventListener('click', () => {
            age.value = button.dataset.priceDays;
            filters.requestSubmit();
        });
    });

    const form = document.getElementById('catalog-price-adjustment');
    if (!form) return;

    const products = Array.from(document.querySelectorAll('input[form="catalog-price-adjustment"][name="productIds"]'));
    const pageSelectors = document.querySelectorAll('[data-price-select-page]');
    const review = document.getElementById('price-review-button');
    const count = document.getElementById('price-selection-count');
    const clearSelection = document.getElementById('clear-price-selection');
    const visibleIds = new Set(products.map(checkbox => checkbox.value));
    const storageKey = 'maidav.catalog.price-selection';
    const filterKey = JSON.stringify([
        form.dataset.selectionOwner,
        ...['lowStock', 'stock', 'q', 'providerId', 'days', 'priceList'].map(name => form.elements.namedItem(name).value)
    ]);
    let selectedIds = new Set();

    function loadSelection() {
        try {
            const saved = JSON.parse(sessionStorage.getItem(storageKey));
            if (saved?.filter === filterKey && Array.isArray(saved.ids)) {
                return new Set(saved.ids);
            }
        } catch {
            // Selection still works on the current page when browser storage is unavailable.
        }
        return null;
    }

    function saveSelection() {
        try {
            sessionStorage.setItem(storageKey, JSON.stringify({ filter: filterKey, ids: [...selectedIds] }));
        } catch {
            // Keep the current selection in memory if storage is unavailable.
        }
    }

    function updateSelection() {
        let visibleCount = 0;
        products.forEach(checkbox => {
            checkbox.checked = selectedIds.has(checkbox.value);
            if (checkbox.checked) visibleCount++;
        });
        const total = selectedIds.size;
        const elsewhere = total - visibleCount;
        const summary = total === 1 ? '1 producto seleccionado' : `${total} productos seleccionados`;
        count.textContent = elsewhere > 0 ? `${summary} · ${elsewhere} de otras páginas` : summary;
        review.disabled = total === 0;
        clearSelection.hidden = total === 0;
        pageSelectors.forEach(checkbox => {
            checkbox.disabled = products.length === 0;
            checkbox.checked = products.length > 0 && visibleCount === products.length;
            checkbox.indeterminate = visibleCount > 0 && visibleCount < products.length;
        });
    }

    products.forEach(checkbox => checkbox.addEventListener('change', () => {
        if (checkbox.checked) selectedIds.add(checkbox.value);
        else selectedIds.delete(checkbox.value);
        saveSelection();
        updateSelection();
    }));
    pageSelectors.forEach(checkbox => checkbox.addEventListener('change', () => {
        visibleIds.forEach(id => {
            if (checkbox.checked) selectedIds.add(id);
            else selectedIds.delete(id);
        });
        saveSelection();
        updateSelection();
    }));
    clearSelection.addEventListener('click', () => {
        selectedIds.clear();
        saveSelection();
        updateSelection();
    });
    form.addEventListener('submit', () => {
        form.querySelectorAll('[data-carried-product]').forEach(input => input.remove());
        selectedIds.forEach(id => {
            if (visibleIds.has(id)) return;
            const input = document.createElement('input');
            input.type = 'hidden';
            input.name = 'productIds';
            input.value = id;
            input.dataset.carriedProduct = '';
            form.append(input);
        });
    });
    window.addEventListener('pageshow', event => {
        if (event.persisted) {
            selectedIds = loadSelection() ?? new Set();
            saveSelection();
            updateSelection();
        }
    });
    if (form.dataset.clearSelection !== 'true') {
        selectedIds = loadSelection() ?? new Set(products.filter(checkbox => checkbox.defaultChecked).map(checkbox => checkbox.value));
    }
    saveSelection();
    updateSelection();

    const preview = document.getElementById('catalog-price-preview');
    if (preview) {
        preview.querySelector('[data-close-price-preview]').addEventListener('click', () => preview.close());
        preview.addEventListener('close', () => review.focus());
        preview.showModal();
    }
})();
