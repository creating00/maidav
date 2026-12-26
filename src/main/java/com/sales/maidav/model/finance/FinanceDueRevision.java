package com.sales.maidav.model.finance;

import com.sales.maidav.model.common.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDate;

@Entity
@Table(name = "finance_due_revisions")
public class FinanceDueRevision extends BaseEntity {
    private Long dueId;
    private LocalDate previousDate;
    private LocalDate newDate;
    private String changedBy;

    protected FinanceDueRevision() {}

    public FinanceDueRevision(Long dueId, LocalDate previousDate, LocalDate newDate, String changedBy) {
        this.dueId = dueId;
        this.previousDate = previousDate;
        this.newDate = newDate;
        this.changedBy = changedBy;
    }
}
