package com.sales.maidav.service.product;

import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.product.PurchaseCostDecision;
import com.sales.maidav.model.product.ProductPriceAdjustment;
import com.sales.maidav.model.product.PriceAdjustmentScope;
import com.sales.maidav.model.product.PriceAdjustmentType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public interface ProductService {
    List<Product> findAll();
    Product findById(Long id);
    Product create(Product product);
    Product update(Long id, Product product);
    void applyPurchaseCost(Product product, BigDecimal newCost, PurchaseCostDecision decision);
    void delete(Long id, String reason);
    long count();
    long countLowStock();
    List<Product> findLowStock();
    Product findByBarcode(String barcode);
    Page<Product> findPageForListing(boolean lowStock, boolean includeOutOfStock, String q, Long providerId, String updateAgeFilter, Pageable pageable);
    Page<Product> findPendingPricePage(MonthlyPriceFilter filter, MonthlyPriceFilter.Period period, Pageable pageable);
    MonthlyPricePreview previewMonthlyIncrease(MonthlyPriceFilter filter, BigDecimal percentage);
    long applyMonthlyIncrease(MonthlyPricePreview preview);
    long bulkAdjustPrices(BigDecimal percentage, Long providerId, PriceAdjustmentType adjustmentType, PriceAdjustmentScope scope);
    List<ProductPriceAdjustment> findRecentAdjustments();
    Map<Long, String> findAdjustmentProductCodes(List<Long> adjustmentIds);
    void undoAdjustment(Long adjustmentId);
    String generateSystemBarcode();
    String renderBarcodeLabelSvg(String barcode);
}
