package com.sales.maidav.repository.product;

import com.sales.maidav.model.product.Product;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {
    @Override
    @EntityGraph(attributePaths = "provider")
    List<Product> findAll();

    @Override
    @EntityGraph(attributePaths = "provider")
    Optional<Product> findById(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") Long id);

    @EntityGraph(attributePaths = "provider")
    List<Product> findAllByActiveTrue();

    long countByActiveTrue();

    @EntityGraph(attributePaths = "provider")
    List<Product> findByProvider_IdAndActiveTrue(Long providerId);

    boolean existsByProvider_IdAndProductCode(Long providerId, String productCode);
    boolean existsByProvider_IdAndProductCodeAndIdNot(Long providerId, String productCode, Long id);
    boolean existsByProductCode(String productCode);
    boolean existsByProductCodeAndIdNot(String productCode, Long id);
    boolean existsByBarcode(String barcode);
    boolean existsByBarcodeAndIdNot(String barcode, Long id);

    @EntityGraph(attributePaths = "provider")
    Optional<Product> findByBarcode(String barcode);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            update products
            set stock_available = stock_available - :quantity,
                updated_at = current_timestamp
            where id = :productId
              and active = true
              and stock_available >= :quantity
            """, nativeQuery = true)
    int decrementStockIfAvailable(@Param("productId") Long productId, @Param("quantity") int quantity);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            update products
            set stock_available = stock_available + :quantity,
                updated_at = current_timestamp
            where id = :productId
            """, nativeQuery = true)
    int incrementStock(@Param("productId") Long productId, @Param("quantity") int quantity);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            update products
            set stock_available = stock_available + :quantity,
                updated_at = current_timestamp
            where id = :productId
              and cast(stock_available as bigint) + :quantity <= 2147483647
            """, nativeQuery = true)
    int incrementStockForPurchase(@Param("productId") Long productId, @Param("quantity") int quantity);

    @Query("select count(p) from Product p where p.active = true and p.stockAvailable <= p.stockMin")
    long countLowStock();

    @Query("select p from Product p join fetch p.provider where p.active = true and p.stockAvailable <= p.stockMin")
    List<Product> findLowStock();

    @EntityGraph(attributePaths = "provider")
    List<Product> findByProvider_Id(Long providerId);

    @Query(value = """
            select p.id from products p
            join providers provider on provider.id = p.provider_id
            where p.active = true
              and (:lowStock = false or p.stock_available <= p.stock_min)
              and ((:includeOutOfStock = true and p.stock_available <= 0)
                   or (:includeOutOfStock = false and p.stock_available > 0))
              and (:providerId is null or provider.id = :providerId)
              and (:term is null
                   or lower(unaccent(coalesce(p.product_code, ''))) like :term
                   or lower(unaccent(coalesce(p.barcode, ''))) like :term
                   or lower(unaccent(p.description)) like :term
                   or lower(unaccent(provider.name)) like :term)
              and (:applyUpdatedAfter = false or coalesce(p.updated_at, p.created_at) >= :updatedAfter)
              and (:applyUpdatedBefore = false or coalesce(p.updated_at, p.created_at) <= :updatedBefore)
            """,
            countQuery = """
            select count(*) from products p
            join providers provider on provider.id = p.provider_id
            where p.active = true
              and (:lowStock = false or p.stock_available <= p.stock_min)
              and ((:includeOutOfStock = true and p.stock_available <= 0)
                   or (:includeOutOfStock = false and p.stock_available > 0))
              and (:providerId is null or provider.id = :providerId)
              and (:term is null
                   or lower(unaccent(coalesce(p.product_code, ''))) like :term
                   or lower(unaccent(coalesce(p.barcode, ''))) like :term
                   or lower(unaccent(p.description)) like :term
                   or lower(unaccent(provider.name)) like :term)
              and (:applyUpdatedAfter = false or coalesce(p.updated_at, p.created_at) >= :updatedAfter)
              and (:applyUpdatedBefore = false or coalesce(p.updated_at, p.created_at) <= :updatedBefore)
            """, nativeQuery = true)
    Page<Long> findIdsPageForListing(@Param("lowStock") boolean lowStock,
                                     @Param("includeOutOfStock") boolean includeOutOfStock,
                                     @Param("providerId") Long providerId,
                                     @Param("term") String term,
                                     @Param("applyUpdatedAfter") boolean applyUpdatedAfter,
                                     @Param("updatedAfter") LocalDateTime updatedAfter,
                                     @Param("applyUpdatedBefore") boolean applyUpdatedBefore,
                                     @Param("updatedBefore") LocalDateTime updatedBefore,
                                     Pageable pageable);

    @EntityGraph(attributePaths = "provider")
    List<Product> findByIdIn(List<Long> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id in :ids order by p.id")
    List<Product> lockProducts(@Param("ids") List<Long> ids);

    String CATALOG_PRICE_FILTER = """
            from products p
            join providers provider on provider.id = p.provider_id
            cross join lateral (
                select cast(max(adjustment.created_at) filter (where
                        adjustment.scope in ('ALL', 'WHOLESALE') and
                        coalesce(item.previous_price_wholesale <> item.new_price_wholesale,
                                 item.previous_price_wholesale_net <> item.new_price_wholesale_net, false)) as date) as wholesale_date,
                       cast(max(adjustment.created_at) filter (where
                        adjustment.scope in ('ALL', 'RETAIL') and
                        coalesce(item.previous_price_retail <> item.new_price_retail,
                                 item.previous_price_retail_net <> item.new_price_retail_net, false)) as date) as retail_date
                from product_price_adjustment_items item
                join product_price_adjustments adjustment on adjustment.id = item.adjustment_id
                where item.product_id = p.id and adjustment.undone = false
            ) dates
            where p.active = true
              and (:lowStock = false or p.stock_available <= p.stock_min)
              and (:stock = 'ALL' or (:stock = 'IN_STOCK' and p.stock_available > 0)
                                  or (:stock = 'OUT_OF_STOCK' and p.stock_available <= 0))
              and (cast(:providerId as bigint) is null or p.provider_id = :providerId)
              and (cast(:term as text) is null
                   or lower(unaccent(coalesce(p.product_code, ''))) like :term
                   or lower(unaccent(coalesce(p.barcode, ''))) like :term
                   or lower(unaccent(p.description)) like :term
                   or lower(unaccent(provider.name)) like :term)
              and (:allAges or (:scope <> 'WHOLESALE' and coalesce(dates.retail_date, cast(p.created_at as date)) <= :cutoff)
                            or (:scope <> 'RETAIL' and coalesce(dates.wholesale_date, cast(p.created_at as date)) <= :cutoff))
            """;

    @Query(value = """
            select p.id, dates.wholesale_date as "wholesaleDate", dates.retail_date as "retailDate"
            """ + CATALOG_PRICE_FILTER + " order by p.id",
            countQuery = "select count(*) " + CATALOG_PRICE_FILTER, nativeQuery = true)
    Page<CatalogPriceDates> findCatalogPriceDates(@Param("scope") String scope, @Param("stock") String stock,
                                                @Param("lowStock") boolean lowStock, @Param("term") String term,
                                                @Param("providerId") Long providerId, @Param("allAges") boolean allAges,
                                                @Param("cutoff") LocalDate cutoff, Pageable pageable);

    @Query(value = "select p.id " + CATALOG_PRICE_FILTER + " and p.id in (:ids) order by p.id", nativeQuery = true)
    List<Long> findMatchingCatalogPriceIds(@Param("scope") String scope, @Param("stock") String stock,
                                          @Param("lowStock") boolean lowStock, @Param("term") String term,
                                          @Param("providerId") Long providerId, @Param("allAges") boolean allAges,
                                          @Param("cutoff") LocalDate cutoff, @Param("ids") List<Long> ids);

    interface CatalogPriceDates {
        Long getId();
        LocalDate getWholesaleDate();
        LocalDate getRetailDate();
    }
}
