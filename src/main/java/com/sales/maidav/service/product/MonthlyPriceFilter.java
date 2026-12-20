package com.sales.maidav.service.product;

import com.sales.maidav.model.product.PriceAdjustmentScope;

import java.time.LocalDate;

import static com.sales.maidav.config.ArgentinaTimeZoneConfig.ARGENTINA_ZONE_ID;

public record MonthlyPriceFilter(PriceAdjustmentScope scope, Stock stock, String query, Long providerId) {
    public MonthlyPriceFilter {
        if (scope != PriceAdjustmentScope.RETAIL && scope != PriceAdjustmentScope.WHOLESALE) {
            throw new InvalidProductException("Seleccione la lista minorista o mayorista");
        }
    }

    public enum Stock { ALL, IN_STOCK, OUT_OF_STOCK }

    public record Period(LocalDate firstDay, LocalDate lastDay, boolean open) {
        public static Period current() {
            return forDay(LocalDate.now(ARGENTINA_ZONE_ID));
        }

        static Period forDay(LocalDate today) {
            LocalDate first = today.withDayOfMonth(15);
            LocalDate last = today.withDayOfMonth(Math.min(30, today.lengthOfMonth()));
            return new Period(first, last, !today.isBefore(first) && !today.isAfter(last));
        }
    }
}
