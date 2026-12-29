package com.sales.maidav.service.product;

import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.product.PurchaseCostDecision;
import org.springframework.security.access.prepost.PreAuthorize;
import com.sales.maidav.model.product.ProductPriceAdjustment;
import com.sales.maidav.model.product.ProductPriceAdjustmentItem;
import com.sales.maidav.model.product.PriceAdjustmentScope;
import com.sales.maidav.model.product.PriceAdjustmentType;
import com.sales.maidav.repository.product.ProductPriceAdjustmentItemRepository;
import com.sales.maidav.repository.product.ProductPriceAdjustmentRepository;
import com.sales.maidav.repository.product.ProductRepository;
import com.sales.maidav.util.SearchTextNormalizer;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static com.sales.maidav.service.sale.CreditPaymentPricingSupport.roundUpToFifty;

@Service
@RequiredArgsConstructor
@Transactional
public class ProductServiceImpl implements ProductService {

    private static final Ean13BarcodeSvgRenderer BARCODE_RENDERER = new Ean13BarcodeSvgRenderer();
    private final ProductRepository productRepository;
    private final ProductPriceAdjustmentRepository productPriceAdjustmentRepository;
    private final ProductPriceAdjustmentItemRepository productPriceAdjustmentItemRepository;

    @Override
    public List<Product> findAll() {
        return productRepository.findAllByActiveTrue();
    }

    @Override
    public Product findById(Long id) {
        return productRepository.findById(id)
                .filter(Product::isActive)
                .orElseThrow(() -> new InvalidProductException("Producto no encontrado o inactivo"));
    }

    @Override
    public Product create(Product product) {
        if (product.getProductCode() == null || product.getProductCode().isBlank()) {
            product.setProductCode(generateUniqueProductCode());
        }
        product.setActive(true);
        validate(product);
        ensureUniqueCode(product.getProvider().getId(), product.getProductCode(), null);
        recalcPrices(product);
        return productRepository.save(product);
    }

    @Override
    public Product update(Long id, Product data) {
        Product product = productRepository.findByIdForUpdate(id)
                .filter(Product::isActive)
                .orElseThrow(() -> new InvalidProductException("Producto no encontrado o inactivo"));
        String preservedProductCode = (product.getProductCode() == null || product.getProductCode().isBlank())
                ? generateUniqueProductCode()
                : product.getProductCode();
        data.setId(id);
        data.setProductCode(preservedProductCode);
        validate(data);
        ensureUniqueCode(data.getProvider().getId(), data.getProductCode(), id);
        PriceSnapshot before = PriceSnapshot.from(product);
        boolean vatChanged = data.getVatRate().compareTo(product.getVatRate()) != 0;
        product.setProvider(data.getProvider());
        product.setProductCode(data.getProductCode());
        product.setBarcode(data.getBarcode());
        product.setDescription(data.getDescription());
        product.setCost(data.getCost());
        product.setPriceWholesaleNet(data.getPriceWholesaleNet());
        product.setPriceRetailNet(data.getPriceRetailNet());
        product.setVatRate(data.getVatRate());
        product.setStockAvailable(data.getStockAvailable());
        product.setStockMin(data.getStockMin());
        product.setStockMax(data.getStockMax());
        product.setImagePath(data.getImagePath());

        if (vatChanged || changedPrice(before.wholesaleNet(), product.getPriceWholesaleNet())) {
            recalcPrices(product, PriceAdjustmentScope.WHOLESALE);
        }
        if (vatChanged || changedPrice(before.retailNet(), product.getPriceRetailNet())) {
            recalcPrices(product, PriceAdjustmentScope.RETAIL);
        }
        saveManualAdjustmentIfNeeded(product, before);
        return product;
    }

    @Override
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE')")
    public void applyPurchaseCost(Product product, BigDecimal newCost, PurchaseCostDecision decision) {
        PriceSnapshot before = PriceSnapshot.from(product);
        if (decision == PurchaseCostDecision.UPDATE_COST_AND_PRICES) {
            if (before.cost().signum() <= 0) {
                throw new InvalidProductException("El costo vigente debe ser positivo para recalcular precios");
            }
            product.setPriceWholesaleNet(before.wholesaleNet().multiply(newCost).divide(before.cost(), 2, RoundingMode.HALF_UP));
            product.setPriceRetailNet(before.retailNet().multiply(newCost).divide(before.cost(), 2, RoundingMode.HALF_UP));
            if (changedPrice(before.wholesaleNet(), product.getPriceWholesaleNet())) {
                recalcPrices(product, PriceAdjustmentScope.WHOLESALE);
            }
            if (changedPrice(before.retailNet(), product.getPriceRetailNet())) {
                recalcPrices(product, PriceAdjustmentScope.RETAIL);
            }
            BigDecimal maximum = new BigDecimal("9999999999.99");
            if (product.getPriceWholesale().compareTo(maximum) > 0 || product.getPriceRetail().compareTo(maximum) > 0) {
                throw new InvalidProductException("Los precios recalculados superan el máximo admitido");
            }
        }
        product.setCost(newCost);
        saveManualAdjustmentIfNeeded(product, before);
    }

    @Override
    public void delete(Long id, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidProductException("Ingresá el motivo de la baja.");
        }
        String normalizedReason = reason.strip();
        if (normalizedReason.length() > Product.DELETION_REASON_MAX_LENGTH) {
            throw new InvalidProductException("El motivo de la baja admite hasta "
                    + Product.DELETION_REASON_MAX_LENGTH + " caracteres.");
        }

        Product product = productRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new InvalidProductException("Producto no encontrado"));
        if (!product.isActive()) {
            return;
        }
        product.setDeletionReason(normalizedReason);
        product.setActive(false);
    }

    @Override
    public long count() {
        return productRepository.countByActiveTrue();
    }

    @Override
    public long countLowStock() {
        return productRepository.countLowStock();
    }

    @Override
    public List<Product> findLowStock() {
        return productRepository.findLowStock();
    }

    @Override
    public Product findByBarcode(String barcode) {
        String normalized = barcode == null ? "" : barcode.trim();
        if (normalized.isEmpty()) {
            throw new InvalidProductException("Codigo de barras invalido");
        }
        return productRepository.findByBarcode(normalized)
                .filter(Product::isActive)
                .orElseThrow(() -> new InvalidProductException("Producto no encontrado"));
    }

    @Override
    public Page<Product> findPageForListing(boolean lowStock, boolean includeOutOfStock, String q, Long providerId, String updateAgeFilter, Pageable pageable) {
        LocalDateTime updatedAfter = null;
        LocalDateTime updatedBefore = null;
        LocalDateTime now = LocalDateTime.now();
        if (updateAgeFilter != null && !updateAgeFilter.isBlank()) {
            switch (updateAgeFilter.trim().toUpperCase(Locale.ROOT)) {
                case "RECENT_15" -> updatedAfter = now.minusDays(15);
                case "RECENT_30" -> updatedAfter = now.minusDays(30);
                case "STALE_30" -> updatedBefore = now.minusDays(30);
                case "STALE_60" -> updatedBefore = now.minusDays(60);
                default -> {
                    updatedAfter = null;
                    updatedBefore = null;
                }
            }
        }
        boolean applyUpdatedAfter = updatedAfter != null;
        boolean applyUpdatedBefore = updatedBefore != null;
        Page<Long> productIds = productRepository.findIdsPageForListing(
                lowStock,
                includeOutOfStock,
                providerId,
                normalizeSearchTerm(q),
                applyUpdatedAfter,
                applyUpdatedAfter ? updatedAfter : now,
                applyUpdatedBefore,
                applyUpdatedBefore ? updatedBefore : now,
                pageable
        );
        return loadProductPage(productIds, pageable);
    }

    @Override
    public Page<CatalogPriceRow> findCatalogPrices(CatalogPriceFilter filter, Pageable pageable) {
        Page<ProductRepository.CatalogPriceDates> dates = findCatalogPriceDates(filter, pageable);
        Map<Long, Product> products = loadProductPage(dates.map(ProductRepository.CatalogPriceDates::getId), pageable)
                .stream().collect(Collectors.toMap(Product::getId, product -> product));
        List<CatalogPriceRow> rows = dates.stream().filter(date -> products.containsKey(date.getId()))
                .map(date -> new CatalogPriceRow(products.get(date.getId()), date.getWholesaleDate(), date.getRetailDate()))
                .toList();
        return new PageImpl<>(rows, pageable, dates.getTotalElements());
    }

    private Page<ProductRepository.CatalogPriceDates> findCatalogPriceDates(CatalogPriceFilter filter, Pageable pageable) {
        return productRepository.findCatalogPriceDates(filter.priceList().name(), filter.stock().name(),
                filter.lowStock(), normalizeSearchTerm(filter.q()), filter.providerId(), filter.days() == 0, filter.cutoff(), pageable);
    }

    private boolean selectionMatchesFilter(CatalogPriceFilter filter, List<Long> ids) {
        return productRepository.findMatchingCatalogPriceIds(filter.priceList().name(), filter.stock().name(),
                filter.lowStock(), normalizeSearchTerm(filter.q()), filter.providerId(), filter.days() == 0,
                filter.cutoff(), ids).size() == ids.size();
    }

    private String normalizeSearchTerm(String query) {
        return query == null || query.isBlank() ? null : "%" + SearchTextNormalizer.normalize(query) + "%";
    }

    private Page<Product> loadProductPage(Page<Long> productIds, Pageable pageable) {
        if (productIds.isEmpty()) {
            return new PageImpl<>(List.of(), pageable, productIds.getTotalElements());
        }
        Map<Long, Product> productsById = productRepository.findByIdIn(productIds.getContent())
                .stream()
                .collect(Collectors.toMap(Product::getId, product -> product));
        List<Product> products = productIds.getContent()
                .stream()
                .map(productsById::get)
                .filter(product -> product != null)
                .toList();
        return new PageImpl<>(products, pageable, productIds.getTotalElements());
    }

    @Override
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('PRODUCT_READ') and hasAuthority('PRODUCT_UPDATE')")
    public PriceAdjustmentPreview previewPriceAdjustment(CatalogPriceFilter filter, int page, List<Long> ids,
                                                         PriceAdjustmentScope scope, PriceAdjustmentType type,
                                                         BigDecimal percentage) {
        if (ids == null || ids.isEmpty() || new HashSet<>(ids).size() != ids.size()) {
            throw new InvalidProductException("Seleccione los productos que quiere ajustar");
        }
        if (scope == null || (type != PriceAdjustmentType.INCREASE && type != PriceAdjustmentType.DISCOUNT)) {
            throw new InvalidProductException("Seleccione un tipo de ajuste y una lista válidos");
        }
        if (percentage == null || percentage.signum() <= 0 || percentage.compareTo(new BigDecimal("9999.99")) > 0
                || percentage.stripTrailingZeros().scale() > 2) {
            throw new InvalidProductException("Ingrese un porcentaje mayor a cero, de hasta 9999,99, con un máximo de dos decimales");
        }
        if (!selectionMatchesFilter(filter, ids)) {
            throw new InvalidProductException("Algún producto seleccionado ya no coincide con los filtros. Revise la selección o límpiela para volver a elegir.");
        }
        List<Product> products = productRepository.findByIdIn(ids).stream()
                .sorted(java.util.Comparator.comparing(Product::getId)).toList();
        if (products.size() != ids.size()) {
            throw new InvalidProductException("La selección cambió. Revise los productos que quiere ajustar.");
        }
        return new PriceAdjustmentPreview(filter, page, scope, type, percentage,
                calculateChanges(products, scope, type, percentage));
    }

    @Override
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('PRODUCT_READ') and hasAuthority('PRODUCT_UPDATE')")
    public long applyPriceAdjustment(PriceAdjustmentPreview preview) {
        List<Long> ids = preview.rows().stream().map(PriceAdjustmentPreview.Row::productId).toList();
        List<Product> products = productRepository.lockProducts(ids);
        if (!selectionMatchesFilter(preview.filter(), ids) || !preview.rows().equals(
                calculateChanges(products, preview.scope(), preview.type(), preview.percentage()))) {
            throw new InvalidProductException("Cambió la selección o alguno de sus precios. Vuelva a revisar el ajuste.");
        }
        if (!preview.hasChanges()) {
            throw new InvalidProductException("El ajuste no modifica ningún precio después del redondeo");
        }

        ProductPriceAdjustment adjustment = new ProductPriceAdjustment();
        adjustment.setAdjustmentType(preview.type());
        adjustment.setPercentage(preview.percentage().setScale(4));
        adjustment.setFactorApplied(calculateFactor(preview.percentage(), preview.type()).setScale(8));
        adjustment.setScope(preview.scope());
        adjustment.setProvider(preview.filter().providerId() == null ? null : products.getFirst().getProvider());
        adjustment.setProductsAffected((int) preview.rows().stream().filter(PriceAdjustmentPreview.Row::hasChanges).count());
        adjustment.setCreatedBy(currentUsername());
        productPriceAdjustmentRepository.save(adjustment);

        Map<Long, Product> productsById = products.stream().collect(Collectors.toMap(Product::getId, product -> product));
        List<ProductPriceAdjustmentItem> items = preview.rows().stream().filter(PriceAdjustmentPreview.Row::hasChanges)
                .map(row -> {
                    Product product = productsById.get(row.productId());
                    PriceSnapshot before = PriceSnapshot.from(product);
                    BigDecimal vat = vatMultiplier(product);
                    if (row.wholesale() != null && row.wholesale().changed()) {
                        product.setPriceWholesale(row.wholesale().newPrice());
                        product.setPriceWholesaleNet(row.wholesale().newPrice().divide(vat, 2, RoundingMode.HALF_UP));
                    }
                    if (row.retail() != null && row.retail().changed()) {
                        product.setPriceRetail(row.retail().newPrice());
                        product.setPriceRetailNet(row.retail().newPrice().divide(vat, 2, RoundingMode.HALF_UP));
                    }
                    ProductPriceAdjustmentItem item = new ProductPriceAdjustmentItem();
                    item.setAdjustment(adjustment);
                    item.setProduct(product);
                    applySnapshots(item, before, PriceSnapshot.from(product));
                    return item;
                }).toList();
        productPriceAdjustmentItemRepository.saveAll(items);
        return items.size();
    }

    private List<PriceAdjustmentPreview.Row> calculateChanges(List<Product> products, PriceAdjustmentScope scope,
                                                              PriceAdjustmentType type, BigDecimal percentage) {
        BigDecimal factor = calculateFactor(percentage, type);
        return products.stream().map(product -> new PriceAdjustmentPreview.Row(
                product.getId(), product.getDescription(), product.getVatRate(),
                scope == PriceAdjustmentScope.RETAIL ? null : calculateChange(product.getPriceWholesale(), factor, type),
                scope == PriceAdjustmentScope.WHOLESALE ? null : calculateChange(product.getPriceRetail(), factor, type)
        )).toList();
    }

    private PriceAdjustmentPreview.Change calculateChange(BigDecimal current, BigDecimal factor, PriceAdjustmentType type) {
        BigDecimal proposed = roundUpToFifty(current.multiply(factor));
        if ((type == PriceAdjustmentType.DISCOUNT && proposed.compareTo(current) >= 0)
                || (type == PriceAdjustmentType.INCREASE && proposed.compareTo(current) <= 0)) {
            proposed = current;
        }
        if (proposed.compareTo(new BigDecimal("9999999999.99")) > 0) {
            throw new InvalidProductException("El ajuste supera el importe máximo admitido");
        }
        return new PriceAdjustmentPreview.Change(current, proposed);
    }

    @Override
    public List<ProductPriceAdjustment> findRecentAdjustments() {
        return productPriceAdjustmentRepository.findTop20ByOrderByCreatedAtDesc();
    }

    @Override
    public Map<Long, String> findAdjustmentProductCodes(List<Long> adjustmentIds) {
        if (adjustmentIds == null || adjustmentIds.isEmpty()) {
            return Map.of();
        }

        Map<Long, List<String>> codesByAdjustment = productPriceAdjustmentItemRepository
                .findByAdjustment_IdIn(adjustmentIds)
                .stream()
                .collect(Collectors.groupingBy(
                        item -> item.getAdjustment().getId(),
                        LinkedHashMap::new,
                        Collectors.mapping(item -> item.getProduct().getProductCode(), Collectors.toList())
                ));

        Map<Long, String> result = new LinkedHashMap<>();
        for (Long adjustmentId : adjustmentIds) {
            List<String> codes = codesByAdjustment.getOrDefault(adjustmentId, List.of()).stream()
                    .distinct()
                    .toList();
            if (codes.isEmpty()) {
                result.put(adjustmentId, "-");
                continue;
            }
            int maxVisible = 3;
            String visibleCodes = String.join(", ", codes.stream().limit(maxVisible).toList());
            if (codes.size() > maxVisible) {
                visibleCodes = visibleCodes + " +" + (codes.size() - maxVisible);
            }
            result.put(adjustmentId, visibleCodes);
        }
        return result;
    }

    @Override
    public void undoAdjustment(Long adjustmentId) {
        ProductPriceAdjustment adjustment = productPriceAdjustmentRepository.findByIdAndUndoneFalse(adjustmentId)
                .orElseThrow(() -> new InvalidProductException("Ajuste no encontrado o ya deshecho"));

        List<Long> productIds = productPriceAdjustmentItemRepository.findProductIdsByAdjustment(adjustmentId);

        if (productIds.isEmpty()) {
            throw new InvalidProductException("No hay productos para deshacer el ajuste");
        }

        List<Product> products = productRepository.lockProducts(productIds);
        List<ProductPriceAdjustmentItem> adjustmentItems = productPriceAdjustmentItemRepository.findByAdjustment_Id(adjustmentId);

        boolean restoredFromSnapshots = false;
        Map<Long, ProductPriceAdjustmentItem> itemByProductId = adjustmentItems.stream()
                .collect(Collectors.toMap(item -> item.getProduct().getId(), item -> item, (left, right) -> left, LinkedHashMap::new));

        for (Product product : products) {
            ProductPriceAdjustmentItem item = itemByProductId.get(product.getId());
            if (item != null && hasSnapshot(item)) {
                restoreSnapshot(product, item);
                restoredFromSnapshots = true;
            }
        }

        if (!restoredFromSnapshots) {
            BigDecimal inverseFactor = BigDecimal.ONE.divide(adjustment.getFactorApplied(), 12, RoundingMode.HALF_UP);
            PriceAdjustmentScope scope = adjustment.getScope() == null ? PriceAdjustmentScope.ALL : adjustment.getScope();
            for (Product product : products) {
                applyFactor(product, inverseFactor, scope);
            }
        }

        adjustment.setUndone(true);
        adjustment.setUndoneAt(LocalDateTime.now());
        adjustment.setUndoneBy(currentUsername());
    }

    @Override
    public String generateSystemBarcode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            String barcode = nextSystemBarcodeCandidate();
            if (!productRepository.existsByBarcode(barcode)) {
                return barcode;
            }
        }
        throw new InvalidProductException("No se pudo generar un codigo de barras unico");
    }

    @Override
    public String renderBarcodeLabelSvg(String barcode) {
        return BARCODE_RENDERER.render(barcode);
    }

    private void ensureUniqueCode(Long providerId, String productCode, Long id) {
        if (providerId == null || productCode == null || productCode.isBlank()) {
            return;
        }
        boolean exists = (id == null)
                ? productRepository.existsByProvider_IdAndProductCode(providerId, productCode)
                : productRepository.existsByProvider_IdAndProductCodeAndIdNot(providerId, productCode, id);
        if (exists) {
            throw new DuplicateProductCodeException("Codigo ya existente para ese proveedor");
        }
    }

    private String generateUniqueProductCode() {
        for (int attempt = 0; attempt < 40; attempt++) {
            String timePart = Long.toString(System.currentTimeMillis(), 36).toUpperCase(Locale.ROOT);
            if (timePart.length() > 6) {
                timePart = timePart.substring(timePart.length() - 6);
            }
            String randomPart = Integer.toString(ThreadLocalRandom.current().nextInt(36 * 36 * 36), 36)
                    .toUpperCase(Locale.ROOT);
            randomPart = String.format(Locale.ROOT, "%3s", randomPart).replace(' ', '0');
            String candidate = "PRD-" + timePart + randomPart;
            if (!productRepository.existsByProductCode(candidate)) {
                return candidate;
            }
        }
        throw new InvalidProductException("No se pudo generar un codigo de producto unico");
    }

    private void validate(Product product) {
        if (product.getProvider() == null || product.getProvider().getId() == null) {
            throw new InvalidProductException("Debe seleccionar un proveedor");
        }
        if (product.getProductCode() == null || product.getProductCode().isBlank()) {
            throw new InvalidProductException("El codigo de producto es obligatorio");
        }
        if (product.getDescription() == null || product.getDescription().isBlank()) {
            throw new InvalidProductException("La descripcion es obligatoria");
        }
        validateBarcode(product.getBarcode(), product.getId());
        if (product.getCost() == null) {
            throw new InvalidProductException("El costo es obligatorio");
        }
        if (product.getPriceWholesaleNet() == null || product.getPriceRetailNet() == null) {
            throw new InvalidProductException("Los precios sin IVA son obligatorios");
        }
        if (!isValidVatRate(product.getVatRate())) {
            throw new InvalidProductException("IVA invalido");
        }
        if (product.getStockAvailable() == null || product.getStockMin() == null || product.getStockMax() == null) {
            throw new InvalidProductException("Stock disponible, minimo y maximo son obligatorios");
        }
        if (product.getStockMin() < 0 || product.getStockMax() < 0 || product.getStockAvailable() < 0) {
            throw new InvalidProductException("Stock no puede ser negativo");
        }
        if (product.getStockMin() > product.getStockMax()) {
            throw new InvalidProductException("Stock minimo no puede ser mayor que stock maximo");
        }
        if (product.getStockAvailable() > product.getStockMax()) {
            throw new InvalidProductException("Stock disponible no puede superar el maximo");
        }
    }

    private void recalcPrices(Product product) {
        recalcPrices(product, PriceAdjustmentScope.ALL);
    }

    private void recalcPrices(Product product, PriceAdjustmentScope scope) {
        BigDecimal vatMultiplier = vatMultiplier(product);

        if (scope != PriceAdjustmentScope.RETAIL) {
            product.setPriceWholesale(product.getPriceWholesaleNet().multiply(vatMultiplier).setScale(2, RoundingMode.HALF_UP));
        }
        if (scope != PriceAdjustmentScope.WHOLESALE) {
            product.setPriceRetail(product.getPriceRetailNet().multiply(vatMultiplier).setScale(2, RoundingMode.HALF_UP));
        }
    }

    private BigDecimal vatMultiplier(Product product) {
        return BigDecimal.ONE.add(product.getVatRate().movePointLeft(2));
    }

    private void saveManualAdjustmentIfNeeded(Product product, PriceSnapshot before) {
        PriceSnapshot after = PriceSnapshot.from(product);
        if (before.equalsPrices(after)) {
            return;
        }

        ProductPriceAdjustment adjustment = new ProductPriceAdjustment();
        adjustment.setAdjustmentType(PriceAdjustmentType.MANUAL);
        adjustment.setPercentage(null);
        adjustment.setFactorApplied(null);
        adjustment.setScope(PriceAdjustmentScope.ALL);
        adjustment.setProvider(product.getProvider());
        adjustment.setProductsAffected(1);
        adjustment.setCreatedBy(currentUsername());
        adjustment.setUndone(false);
        productPriceAdjustmentRepository.save(adjustment);

        ProductPriceAdjustmentItem item = new ProductPriceAdjustmentItem();
        item.setAdjustment(adjustment);
        item.setProduct(product);
        applySnapshots(item, before, after);
        productPriceAdjustmentItemRepository.save(item);
    }

    private void applySnapshots(ProductPriceAdjustmentItem item, PriceSnapshot before, PriceSnapshot after) {
        if (before == null || after == null) {
            return;
        }
        item.setPreviousCost(before.cost());
        item.setNewCost(after.cost());
        item.setPreviousPriceWholesaleNet(before.wholesaleNet());
        item.setNewPriceWholesaleNet(after.wholesaleNet());
        item.setPreviousPriceRetailNet(before.retailNet());
        item.setNewPriceRetailNet(after.retailNet());
        item.setPreviousPriceWholesale(before.wholesale());
        item.setNewPriceWholesale(after.wholesale());
        item.setPreviousPriceRetail(before.retail());
        item.setNewPriceRetail(after.retail());
        item.setPreviousVatRate(before.vat());
        item.setNewVatRate(after.vat());
    }

    private boolean hasSnapshot(ProductPriceAdjustmentItem item) {
        return item.getPreviousCost() != null
                || item.getPreviousPriceWholesaleNet() != null
                || item.getPreviousPriceRetailNet() != null;
    }

    private void restoreSnapshot(Product product, ProductPriceAdjustmentItem item) {
        if (changedPrice(item.getPreviousCost(), item.getNewCost())) {
            product.setCost(item.getPreviousCost());
        }
        boolean restoreVat = changedPrice(item.getPreviousVatRate(), item.getNewVatRate());
        if (restoreVat) {
            product.setVatRate(item.getPreviousVatRate());
        }
        boolean originalVat = item.getPreviousVatRate() != null
                && product.getVatRate().compareTo(item.getPreviousVatRate()) == 0;
        if (restoreVat || changedPrice(item.getPreviousPriceWholesaleNet(), item.getNewPriceWholesaleNet())
                || changedPrice(item.getPreviousPriceWholesale(), item.getNewPriceWholesale())) {
            product.setPriceWholesaleNet(item.getPreviousPriceWholesaleNet());
            if (originalVat && item.getPreviousPriceWholesale() != null) {
                product.setPriceWholesale(item.getPreviousPriceWholesale());
            } else {
                recalcPrices(product, PriceAdjustmentScope.WHOLESALE);
            }
        }
        if (restoreVat || changedPrice(item.getPreviousPriceRetailNet(), item.getNewPriceRetailNet())
                || changedPrice(item.getPreviousPriceRetail(), item.getNewPriceRetail())) {
            product.setPriceRetailNet(item.getPreviousPriceRetailNet());
            if (originalVat && item.getPreviousPriceRetail() != null) {
                product.setPriceRetail(item.getPreviousPriceRetail());
            } else {
                recalcPrices(product, PriceAdjustmentScope.RETAIL);
            }
        }
    }

    private boolean changedPrice(BigDecimal previous, BigDecimal adjusted) {
        return previous != null && (adjusted == null || previous.compareTo(adjusted) != 0);
    }

    private BigDecimal calculateFactor(BigDecimal percentage, PriceAdjustmentType adjustmentType) {
        BigDecimal decimalPercentage = percentage.divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);
        if (adjustmentType == PriceAdjustmentType.INCREASE) {
            return BigDecimal.ONE.add(decimalPercentage);
        }
        if (decimalPercentage.compareTo(BigDecimal.ONE) >= 0) {
            throw new InvalidProductException("El descuento debe ser menor a 100%");
        }
        return BigDecimal.ONE.subtract(decimalPercentage);
    }

    private void applyFactor(Product product, BigDecimal factor, PriceAdjustmentScope scope) {
        if (scope == PriceAdjustmentScope.ALL) {
            product.setCost(scalePrice(product.getCost(), factor));
        }
        if (scope != PriceAdjustmentScope.RETAIL) {
            product.setPriceWholesaleNet(scalePrice(product.getPriceWholesaleNet(), factor));
        }
        if (scope != PriceAdjustmentScope.WHOLESALE) {
            product.setPriceRetailNet(scalePrice(product.getPriceRetailNet(), factor));
        }
        recalcPrices(product, scope);
    }

    private BigDecimal scalePrice(BigDecimal price, BigDecimal factor) {
        return price.multiply(factor).setScale(2, RoundingMode.HALF_UP);
    }

    private String currentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return "sistema";
        }
        return authentication.getName();
    }

    private boolean isValidVatRate(BigDecimal vatRate) {
        if (vatRate == null) {
            return false;
        }
        return vatRate.compareTo(BigDecimal.ZERO) == 0
                || vatRate.compareTo(new BigDecimal("10.50")) == 0
                || vatRate.compareTo(new BigDecimal("21.00")) == 0;
    }

    private void validateBarcode(String barcode, Long productId) {
        if (barcode == null || barcode.isBlank()) {
            return;
        }
        String normalized = barcode.trim();
        if (!normalized.matches("^\\d{8,14}$")) {
            throw new InvalidProductException("El codigo de barras debe tener entre 8 y 14 digitos");
        }
        boolean exists = productId == null
                ? productRepository.existsByBarcode(normalized)
                : productRepository.existsByBarcodeAndIdNot(normalized, productId);
        if (exists) {
            throw new InvalidProductException("El codigo de barras ya pertenece a otro producto");
        }
    }

    private String nextSystemBarcodeCandidate() {
        long base = 200_000_000_000L + ThreadLocalRandom.current().nextLong(100_000_000_000L);
        String firstTwelve = String.valueOf(base).substring(0, 12);
        return firstTwelve + ean13CheckDigit(firstTwelve);
    }

    private int ean13CheckDigit(String firstTwelveDigits) {
        int sum = 0;
        for (int i = 0; i < firstTwelveDigits.length(); i++) {
            int digit = Character.digit(firstTwelveDigits.charAt(i), 10);
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        return (10 - (sum % 10)) % 10;
    }

    private record PriceSnapshot(BigDecimal cost, BigDecimal wholesaleNet, BigDecimal retailNet,
                                 BigDecimal wholesale, BigDecimal retail, BigDecimal vat) {
        private static PriceSnapshot from(Product product) {
            return new PriceSnapshot(product.getCost(), product.getPriceWholesaleNet(), product.getPriceRetailNet(),
                    product.getPriceWholesale(), product.getPriceRetail(), product.getVatRate());
        }

        private boolean equalsPrices(PriceSnapshot other) {
            if (other == null) {
                return false;
            }
            return equalsAmount(cost, other.cost)
                    && equalsAmount(wholesaleNet, other.wholesaleNet)
                    && equalsAmount(retailNet, other.retailNet)
                    && equalsAmount(wholesale, other.wholesale)
                    && equalsAmount(retail, other.retail)
                    && equalsAmount(vat, other.vat);
        }

        private static boolean equalsAmount(BigDecimal left, BigDecimal right) {
            if (left == null && right == null) {
                return true;
            }
            if (left == null || right == null) {
                return false;
            }
            return left.compareTo(right) == 0;
        }
    }
}
