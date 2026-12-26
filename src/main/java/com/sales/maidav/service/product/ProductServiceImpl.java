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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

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

        recalcPrices(product);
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
            recalcPrices(product);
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
    public Page<Product> findPendingPricePage(MonthlyPriceFilter filter, MonthlyPriceFilter.Period period,
                                             Pageable pageable) {
        return loadProductPage(findPendingPriceIds(filter, period, pageable), pageable);
    }

    private Page<Long> findPendingPriceIds(MonthlyPriceFilter filter, MonthlyPriceFilter.Period period,
                                           Pageable pageable) {
        return productRepository.findPendingPriceIds(filter.scope().name(), filter.stock().name(),
                normalizeSearchTerm(filter.query()), filter.providerId(), period.firstDay().atStartOfDay(),
                period.lastDay().plusDays(1).atStartOfDay(), pageable);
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
    public MonthlyPricePreview previewMonthlyIncrease(MonthlyPriceFilter filter, BigDecimal percentage) {
        MonthlyPriceFilter.Period period = MonthlyPriceFilter.Period.current();
        if (!period.open()) {
            throw new InvalidProductException("El período mensual de ajustes está cerrado");
        }
        if (percentage == null || percentage.signum() <= 0 || percentage.compareTo(new BigDecimal("9999.99")) > 0
                || percentage.stripTrailingZeros().scale() > 2) {
            throw new InvalidProductException("Ingrese un porcentaje mayor a cero, de hasta 9999,99, con un máximo de dos decimales");
        }
        List<Long> ids = findPendingPriceIds(filter, period, Pageable.unpaged()).getContent();
        if (ids.isEmpty()) {
            throw new InvalidProductException("No hay productos pendientes para actualizar");
        }
        return new MonthlyPricePreview(filter, period, percentage, ids);
    }

    @Override
    public long applyMonthlyIncrease(MonthlyPricePreview preview) {
        List<Product> products = productRepository.lockProducts(preview.productIds());
        MonthlyPriceFilter.Period period = MonthlyPriceFilter.Period.current();
        if (!period.open() || !period.equals(preview.period())) {
            throw new InvalidProductException("El período de la vista previa se cerró");
        }
        MonthlyPriceFilter filter = preview.filter();
        List<Long> ids = findPendingPriceIds(filter, period, Pageable.unpaged()).getContent();
        if (products.size() != ids.size() || !ids.equals(preview.productIds())) {
            throw new InvalidProductException("Cambió el listado de productos pendientes. Vuelva a revisar el aumento.");
        }
        return applyPriceAdjustment(products, preview.percentage(), filter.providerId(), PriceAdjustmentType.INCREASE,
                filter.scope(), true);
    }

    @Override
    public long bulkAdjustPrices(BigDecimal percentage, Long providerId, PriceAdjustmentType adjustmentType, PriceAdjustmentScope scope) {
        if (percentage == null || percentage.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidProductException("El porcentaje debe ser mayor a cero");
        }
        if (adjustmentType == null) {
            throw new InvalidProductException("Tipo de ajuste invalido");
        }
        if (scope == null) {
            throw new InvalidProductException("Alcance de ajuste invalido");
        }

        List<Long> ids = productRepository.findActiveIds(providerId);
        List<Product> products = ids.isEmpty() ? List.of() : productRepository.lockProducts(ids).stream()
                .filter(Product::isActive)
                .filter(product -> providerId == null || providerId.equals(product.getProvider().getId()))
                .toList();

        if (products.isEmpty()) {
            throw new InvalidProductException("No hay productos para actualizar");
        }


        return applyPriceAdjustment(products, percentage, providerId, adjustmentType, scope, false);
    }

    private long applyPriceAdjustment(List<Product> products, BigDecimal percentage, Long providerId,
                                      PriceAdjustmentType adjustmentType, PriceAdjustmentScope scope, boolean monthly) {
        BigDecimal factor = calculateFactor(percentage, adjustmentType);

        Map<Long, PriceSnapshot> beforeSnapshots = new LinkedHashMap<>();
        for (Product product : products) {
            PriceSnapshot before = PriceSnapshot.from(product);
            if (monthly) {
                BigDecimal currentPrice = scope == PriceAdjustmentScope.RETAIL ? before.retailNet() : before.wholesaleNet();
                if (currentPrice.compareTo(scalePrice(currentPrice, factor)) == 0) {
                    continue;
                }
            }
            applyFactor(product, factor, scope);
            if (monthly) {
                validateAdjustedPrice(product, scope);
            }
            beforeSnapshots.put(product.getId(), before);
        }
        if (beforeSnapshots.isEmpty()) {
            throw new InvalidProductException("El aumento no cambia ningún precio después del redondeo");
        }

        ProductPriceAdjustment adjustment = new ProductPriceAdjustment();
        adjustment.setAdjustmentType(adjustmentType);
        adjustment.setPercentage(percentage.setScale(4, RoundingMode.HALF_UP));
        adjustment.setFactorApplied(factor.setScale(8, RoundingMode.HALF_UP));
        adjustment.setScope(scope);
        adjustment.setProvider(providerId == null ? null : products.get(0).getProvider());
        adjustment.setProductsAffected(beforeSnapshots.size());
        adjustment.setCreatedBy(currentUsername());
        adjustment.setUndone(false);
        productPriceAdjustmentRepository.save(adjustment);

        List<ProductPriceAdjustmentItem> items = products.stream()
                .filter(product -> beforeSnapshots.containsKey(product.getId()))
                .map(product -> {
                    ProductPriceAdjustmentItem item = new ProductPriceAdjustmentItem();
                    item.setAdjustment(adjustment);
                    item.setProduct(product);
                    PriceSnapshot before = beforeSnapshots.get(product.getId());
                    PriceSnapshot after = PriceSnapshot.from(product);
                    applySnapshots(item, before, after);
                    return item;
                })
                .toList();
        productPriceAdjustmentItemRepository.saveAll(items);

        return beforeSnapshots.size();
    }

    private void validateAdjustedPrice(Product product, PriceAdjustmentScope scope) {
        BigDecimal net = scope == PriceAdjustmentScope.RETAIL ? product.getPriceRetailNet() : product.getPriceWholesaleNet();
        BigDecimal gross = scope == PriceAdjustmentScope.RETAIL ? product.getPriceRetail() : product.getPriceWholesale();
        if (net.precision() > 12 || gross.precision() > 12) {
            throw new InvalidProductException("El aumento supera el importe admitido para el producto " + product.getProductCode());
        }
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
        BigDecimal vatMultiplier = BigDecimal.ONE
                .add(product.getVatRate().divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP));

        if (scope != PriceAdjustmentScope.RETAIL) {
            product.setPriceWholesale(product.getPriceWholesaleNet().multiply(vatMultiplier).setScale(2, RoundingMode.HALF_UP));
        }
        if (scope != PriceAdjustmentScope.WHOLESALE) {
            product.setPriceRetail(product.getPriceRetailNet().multiply(vatMultiplier).setScale(2, RoundingMode.HALF_UP));
        }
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
        if (changedPrice(item.getPreviousPriceWholesaleNet(), item.getNewPriceWholesaleNet())) {
            product.setPriceWholesaleNet(item.getPreviousPriceWholesaleNet());
            recalcPrices(product, PriceAdjustmentScope.WHOLESALE);
        }
        if (changedPrice(item.getPreviousPriceRetailNet(), item.getNewPriceRetailNet())) {
            product.setPriceRetailNet(item.getPreviousPriceRetailNet());
            recalcPrices(product, PriceAdjustmentScope.RETAIL);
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

    private record PriceSnapshot(BigDecimal cost, BigDecimal wholesaleNet, BigDecimal retailNet) {
        private static PriceSnapshot from(Product product) {
            return new PriceSnapshot(product.getCost(), product.getPriceWholesaleNet(), product.getPriceRetailNet());
        }

        private boolean equalsPrices(PriceSnapshot other) {
            if (other == null) {
                return false;
            }
            return equalsAmount(cost, other.cost)
                    && equalsAmount(wholesaleNet, other.wholesaleNet)
                    && equalsAmount(retailNet, other.retailNet);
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
