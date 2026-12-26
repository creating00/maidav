package com.sales.maidav.repository.finance;

import com.sales.maidav.model.finance.FinanceDue;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface FinanceDueRepository extends JpaRepository<FinanceDue, Long> {
    Optional<FinanceDue> findByPurchaseId(Long purchaseId);

    Optional<FinanceDue> findByAccountIdAndOperationToken(Long accountId, String operationToken);

    Page<FinanceDue> findBySettledOnIsNullAndRejectedOnIsNullOrderByDueOnAscIdAsc(Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select due from FinanceDue due where due.id = :id")
    Optional<FinanceDue> findForUpdate(@Param("id") Long id);
}
