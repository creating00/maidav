package com.sales.maidav.service.product;

import com.sales.maidav.model.product.PriceAdjustmentScope;
import com.sales.maidav.model.product.PriceAdjustmentType;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public record PriceAdjustmentPreview(CatalogPriceFilter filter, int page, PriceAdjustmentScope scope,
                                     PriceAdjustmentType type, BigDecimal percentage, List<Row> rows) {
    public PriceAdjustmentPreview {
        rows = List.copyOf(rows);
    }

    public boolean hasChanges() {
        return rows.stream().anyMatch(Row::hasChanges);
    }

    public record Row(long productId, String description, BigDecimal vat, Change wholesale, Change retail) {
        public List<Change> changes() {
            return Stream.of(wholesale, retail).filter(Objects::nonNull).toList();
        }

        public boolean hasChanges() {
            return (wholesale != null && wholesale.changed()) || (retail != null && retail.changed());
        }
    }

    public record Change(BigDecimal currentPrice, BigDecimal newPrice) {
        public boolean changed() {
            return currentPrice.compareTo(newPrice) != 0;
        }
    }
}
