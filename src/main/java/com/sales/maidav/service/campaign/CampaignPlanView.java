package com.sales.maidav.service.campaign;

import com.sales.maidav.model.campaign.CampaignPlan;
import com.sales.maidav.model.sale.PaymentFrequency;
import java.math.BigDecimal;

public record CampaignPlanView(Long id, String name, PaymentFrequency frequency, int count,
                               BigDecimal cashInstallment, BigDecimal transferInstallment) {
    public CampaignPlanView(CampaignPlan plan) {
        this(plan.getId(), plan.getName(), plan.getFrequency(), plan.getInstallmentCount(), plan.getCashInstallment(), plan.getTransferInstallment());
    }
    public boolean isFinanced() { return frequency != null; }
    public boolean isCashBenefit() { return frequency != PaymentFrequency.DAILY; }
    public BigDecimal getCashTotal() { return cashInstallment.multiply(BigDecimal.valueOf(count)); }
    public BigDecimal getTransferTotal() { return transferInstallment.multiply(BigDecimal.valueOf(count)); }
}
