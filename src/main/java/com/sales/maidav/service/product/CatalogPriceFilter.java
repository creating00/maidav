package com.sales.maidav.service.product;

import com.sales.maidav.model.product.PriceAdjustmentScope;

import java.time.LocalDate;

import static com.sales.maidav.config.ArgentinaTimeZoneConfig.ARGENTINA_ZONE_ID;

public record CatalogPriceFilter(Boolean lowStock, Stock stock, String q, Long providerId,
                                 Integer days, PriceAdjustmentScope priceList) {
    public CatalogPriceFilter {
        lowStock = Boolean.TRUE.equals(lowStock);
        stock = stock == null ? Stock.ALL : stock;
        days = days == null ? 0 : Math.max(0, days);
        priceList = priceList == null ? PriceAdjustmentScope.RETAIL : priceList;
    }

    public enum Stock { ALL, IN_STOCK, OUT_OF_STOCK }

    public LocalDate cutoff() {
        return LocalDate.now(ARGENTINA_ZONE_ID).minusDays(days);
    }
}
