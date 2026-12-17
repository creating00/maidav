package com.sales.maidav.service.campaign;

import com.sales.maidav.model.sale.PaymentFrequency;
import java.math.BigDecimal;

/** Configuration snapshot used only for the normal comparison column. */
public record CampaignReferencePlan(String key, String name, PaymentFrequency frequency, int count,
                                    BigDecimal multiplier, BigDecimal surcharge, BigDecimal debitMultiplier) {
    public BigDecimal cashFee(BigDecimal base) {
        if (frequency == null) return CampaignPricing.round50(base.multiply(multiplier));
        return CampaignPricing.round50(transferFee(base).divide(surcharge, 10, java.math.RoundingMode.HALF_UP));
    }
    public BigDecimal transferFee(BigDecimal base) {
        return frequency == null ? CampaignPricing.round50(base.multiply(debitMultiplier))
                : CampaignPricing.round50(base.multiply(multiplier).multiply(surcharge).divide(BigDecimal.valueOf(count), 10, java.math.RoundingMode.HALF_UP));
    }
}
