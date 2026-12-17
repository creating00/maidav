package com.sales.maidav.service.campaign;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Pricing for new campaign plans. Stored amounts are immutable snapshots. */
public final class CampaignPricing {
    public static final BigDecimal SURCHARGE = new BigDecimal("1.26");
    private static final BigDecimal FIFTY = new BigDecimal("50");
    private static final BigDecimal MAX = new BigDecimal("9999999999.99");
    private CampaignPricing() {}

    public static BigDecimal round50(BigDecimal amount) {
        return amount.divide(FIFTY, 0, RoundingMode.CEILING).multiply(FIFTY).setScale(2);
    }

    public static BigDecimal cashFee(BigDecimal base, BigDecimal multiplier, int count) {
        if (base == null || base.signum() <= 0 || base.compareTo(MAX) > 0 || base.stripTrailingZeros().scale() > 2
                || multiplier == null || multiplier.signum() <= 0 || multiplier.compareTo(new BigDecimal("9999.9999")) > 0
                || multiplier.stripTrailingZeros().scale() > 4 || count < 1 || count > 365) {
            throw new InvalidCampaignException("Revise la base, multiplicador y cantidad de cuotas (1 a 365)");
        }
        BigDecimal fee = round50(base.multiply(multiplier).divide(BigDecimal.valueOf(count), 10, RoundingMode.HALF_UP));
        validateTotal(transferFee(fee).multiply(BigDecimal.valueOf(count)));
        return fee;
    }

    public static BigDecimal transferFee(BigDecimal cash) { return round50(cash.multiply(SURCHARGE)); }

    public static void validateTotal(BigDecimal amount) {
        if (amount.signum() <= 0 || amount.compareTo(MAX) > 0) throw new InvalidCampaignException("El total del plan excede el importe permitido");
    }
}
