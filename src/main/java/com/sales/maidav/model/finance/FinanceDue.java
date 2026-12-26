package com.sales.maidav.model.finance;

import com.sales.maidav.model.common.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "finance_dues")
@Getter
@Setter
public class FinanceDue extends BaseEntity {
    public enum Kind {
        ISSUED_CHEQUE("Cheque entregado"),
        SUPPLIER_CREDIT("Cuenta corriente"),
        RECEIVED_CHEQUE("Cheque recibido");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    @Enumerated(EnumType.STRING)
    private Kind kind;
    private Long purchaseId;
    private Long accountId;
    private String counterparty;
    private BigDecimal amount;
    private String reference;
    private String operationToken;
    private LocalDate registeredOn;
    private LocalDate dueOn;
    private String registeredBy;
    private LocalDate settledOn;
    private String settledBy;
    private String settlementMethod;
    private Long creditPaymentId;
    private LocalDate rejectedOn;
    private String rejectedBy;

    public boolean isPending() {
        return settledOn == null && rejectedOn == null;
    }

    public String daysLabel(LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, dueOn);
        if (days == 0) return "Vence hoy";
        if (days == 1) return "Falta 1 día";
        if (days == -1) return "Vencido hace 1 día";
        return days > 0 ? "Faltan " + days + " días" : "Vencido hace " + -days + " días";
    }
}
