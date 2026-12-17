package com.sales.maidav.model.campaign;

import com.sales.maidav.model.common.BaseEntity;
import com.sales.maidav.model.sale.PaymentFrequency;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;

@Entity
@Table(name = "campaign_plans")
@Getter
@Setter
public class CampaignPlan extends BaseEntity {
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "campaign_item_id", nullable = false)
    private CampaignItem item;
    @Column(nullable = false, length = 100)
    private String name;
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private PaymentFrequency frequency;
    @Column(name = "installment_count", nullable = false)
    private int installmentCount;
    @Column(nullable = false, precision = 8, scale = 4)
    private BigDecimal multiplier;
    @Column(name = "cash_installment", nullable = false, precision = 12, scale = 2)
    private BigDecimal cashInstallment;
    @Column(name = "transfer_installment", nullable = false, precision = 12, scale = 2)
    private BigDecimal transferInstallment;
    @Column(name = "normal_cash_installment", precision = 12, scale = 2)
    private BigDecimal normalCashInstallment;
    @Column(name = "normal_transfer_installment", precision = 12, scale = 2)
    private BigDecimal normalTransferInstallment;
    @Column(name = "normal_installment_count")
    private Integer normalInstallmentCount;

    public BigDecimal getCashTotal() { return cashInstallment.multiply(BigDecimal.valueOf(installmentCount)); }
    public BigDecimal getTransferTotal() { return transferInstallment.multiply(BigDecimal.valueOf(installmentCount)); }
    public BigDecimal getNormalCashTotal() { return normalCashInstallment == null ? null : normalCashInstallment.multiply(BigDecimal.valueOf(normalInstallmentCount)); }
    public String getFrequencyLabel() { return frequency == null ? "Pago único" : switch (frequency) { case DAILY -> "Diaria"; case WEEKLY -> "Semanal"; case BIWEEKLY -> "Quincenal"; case MONTHLY -> "Mensual"; }; }
}
