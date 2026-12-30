package com.sales.maidav.repository.product;

import com.sales.maidav.model.product.ProductPriceAdjustmentItem;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ProductPriceAdjustmentItemRepository extends JpaRepository<ProductPriceAdjustmentItem, Long> {
    @Query("select item.product.id from ProductPriceAdjustmentItem item where item.adjustment.id = :adjustmentId")
    List<Long> findProductIdsByAdjustment(@Param("adjustmentId") Long adjustmentId);

    @EntityGraph(attributePaths = {"product", "adjustment"})
    List<ProductPriceAdjustmentItem> findByAdjustment_Id(Long adjustmentId);

    @EntityGraph(attributePaths = {"product", "adjustment"})
    List<ProductPriceAdjustmentItem> findByAdjustment_IdIn(List<Long> adjustmentIds);
}
