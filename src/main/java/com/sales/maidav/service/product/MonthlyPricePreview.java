package com.sales.maidav.service.product;

import java.math.BigDecimal;
import java.util.List;

public record MonthlyPricePreview(MonthlyPriceFilter filter, MonthlyPriceFilter.Period period,
                                  BigDecimal percentage, List<Long> productIds) {
    public MonthlyPricePreview {
        productIds = List.copyOf(productIds);
    }
}
