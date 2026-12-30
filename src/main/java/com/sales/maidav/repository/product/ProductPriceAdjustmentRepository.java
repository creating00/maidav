package com.sales.maidav.repository.product;

import com.sales.maidav.model.product.ProductPriceAdjustment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface ProductPriceAdjustmentRepository extends JpaRepository<ProductPriceAdjustment, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ProductPriceAdjustment> findByIdAndUndoneFalse(Long id);

    @EntityGraph(attributePaths = "provider")
    List<ProductPriceAdjustment> findTop20ByOrderByCreatedAtDesc();
}
