package com.sales.maidav.service.sale;

import com.sales.maidav.model.client.Client;
import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.sale.AccountStatus;
import com.sales.maidav.model.sale.CreditAccount;
import com.sales.maidav.model.sale.CreditInstallment;
import com.sales.maidav.model.sale.InstallmentStatus;
import com.sales.maidav.model.sale.PaymentFrequency;
import com.sales.maidav.model.sale.PaymentType;
import com.sales.maidav.model.sale.Sale;
import com.sales.maidav.model.sale.SaleItem;
import com.sales.maidav.model.sale.SaleIdempotencyKey;
import com.sales.maidav.model.sale.SaleSellerChange;
import com.sales.maidav.model.sale.SaleStatus;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.model.user.User;
import com.sales.maidav.repository.product.ProductRepository;
import com.sales.maidav.repository.sale.CreditAccountRepository;
import com.sales.maidav.repository.sale.CreditInstallmentRepository;
import com.sales.maidav.repository.sale.CreditPaymentRepository;
import com.sales.maidav.repository.sale.SaleItemRepository;
import com.sales.maidav.repository.sale.SaleIdempotencyKeyRepository;
import com.sales.maidav.repository.sale.SaleRepository;
import com.sales.maidav.repository.sale.SaleSellerChangeRepository;
import com.sales.maidav.repository.user.UserRepository;
import com.sales.maidav.service.settings.CompanySettingsService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SaleServiceImplTest {

    @Mock
    private SaleRepository saleRepository;
    @Mock
    private SaleItemRepository saleItemRepository;
    @Mock
    private SaleIdempotencyKeyRepository saleIdempotencyKeyRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private CreditAccountRepository creditAccountRepository;
    @Mock
    private CreditInstallmentRepository creditInstallmentRepository;
    @Mock
    private CreditPaymentRepository creditPaymentRepository;
    @Mock
    private SaleSellerChangeRepository saleSellerChangeRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private EntityManager entityManager;
    @Mock
    private CompanySettingsService companySettingsService;

    private SaleServiceImpl saleService;

    @BeforeEach
    void setUp() {
        saleService = new SaleServiceImpl(
                saleRepository,
                saleItemRepository,
                saleIdempotencyKeyRepository,
                productRepository,
                creditAccountRepository,
                creditInstallmentRepository,
                creditPaymentRepository,
                saleSellerChangeRepository,
                userRepository,
                entityManager,
                companySettingsService,
                org.mockito.Mockito.mock(com.sales.maidav.service.campaign.CampaignService.class)
        );
        lenient().when(productRepository.decrementStockIfAvailable(anyLong(), anyInt())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createSaleRejectsInactiveProductBeforeChangingStock() {
        Product product = new Product();
        product.setActive(false);
        when(productRepository.findById(531L)).thenReturn(Optional.of(product));
        assertThatThrownBy(() -> saleService.createSale(new Client(), new User(), PaymentType.CASH,
                LocalDate.now(), null, null, List.of(), BigDecimal.ZERO, null,
                List.of(new SaleItemInput(531L, 1, BigDecimal.TEN))))
                .isInstanceOf(InvalidSaleException.class).hasMessageContaining("inactivo");
        verify(productRepository, never()).decrementStockIfAvailable(anyLong(), anyInt());
        verify(saleRepository, never()).save(any(Sale.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"3,1,true", "3,3,true", "3,4,false", "0,1,false"})
    void editKeepsHistoricalInactiveProductsWithoutAddingUnits(int previousQuantity, int quantity, boolean allowed) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin@maidav.com", "secret", List.of(() -> "ROLE_ADMIN")));
        Sale sale = new Sale();
        sale.setId(53L);
        sale.setStatus(SaleStatus.ACTIVE);
        sale.setPaymentType(PaymentType.CASH);
        Product product = new Product();
        product.setId(531L);
        product.setActive(false);
        SaleItem oldItem = new SaleItem();
        oldItem.setProduct(product);
        oldItem.setQuantity(previousQuantity);
        when(saleRepository.findById(53L)).thenReturn(Optional.of(sale));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(53L))
                .thenReturn(previousQuantity == 0 ? List.of() : List.of(oldItem));
        when(productRepository.findById(531L)).thenReturn(Optional.of(product));
        org.assertj.core.api.ThrowableAssert.ThrowingCallable update = () -> saleService.updateSale(53L,
                new Client(), new User(), PaymentType.CASH, LocalDate.now(), null, null, List.of(),
                BigDecimal.ZERO, null, List.of(new SaleItemInput(531L, quantity, BigDecimal.TEN)));
        if (allowed) {
            org.assertj.core.api.Assertions.assertThatCode(update).doesNotThrowAnyException();
            if (quantity < previousQuantity) {
                verify(productRepository).incrementStock(531L, previousQuantity - quantity);
            }
        } else {
            assertThatThrownBy(update).isInstanceOf(InvalidSaleException.class).hasMessageContaining("inactivo");
            verify(saleRepository, never()).save(any(Sale.class));
            verify(saleItemRepository, never()).deleteAll(any());
        }
        verify(productRepository, never()).decrementStockIfAvailable(anyLong(), anyInt());
    }

    @Test
    void duplicateRowsCannotIncreaseInactiveProductQuantity() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin@maidav.com", "secret", List.of(() -> "ROLE_ADMIN")));
        Sale sale = new Sale();
        sale.setId(53L);
        sale.setStatus(SaleStatus.ACTIVE);
        sale.setPaymentType(PaymentType.CASH);
        Product product = new Product();
        product.setId(531L);
        product.setActive(false);
        SaleItem oldItem = new SaleItem();
        oldItem.setProduct(product);
        oldItem.setQuantity(3);
        when(saleRepository.findById(53L)).thenReturn(Optional.of(sale));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(53L)).thenReturn(List.of(oldItem));
        when(productRepository.findById(531L)).thenReturn(Optional.of(product));
        assertThatThrownBy(() -> saleService.updateSale(53L, new Client(), new User(), PaymentType.CASH,
                LocalDate.now(), null, null, List.of(), BigDecimal.ZERO, null,
                List.of(new SaleItemInput(531L, 2, BigDecimal.TEN), new SaleItemInput(531L, 2, BigDecimal.TEN))))
                .isInstanceOf(InvalidSaleException.class).hasMessageContaining("inactivo");
        verify(productRepository, never()).decrementStockIfAvailable(anyLong(), anyInt());
    }
    @Test
    void findAllUsesNewestFirstRepositoryMethod() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale newest = new Sale();
        newest.setId(2L);
        Sale oldest = new Sale();
        oldest.setId(1L);
        when(saleRepository.findAllByOrderBySaleDateDescIdDesc()).thenReturn(List.of(newest, oldest));

        List<Sale> sales = saleService.findAll();

        assertThat(sales).containsExactly(newest, oldest);
        verify(saleRepository).findAllByOrderBySaleDateDescIdDesc();
    }

    @Test
    void findPageDelegatesNormalizedFiltersToDatabase() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );
        Sale sale = new Sale();
        Page<Sale> expected = new PageImpl<>(List.of(sale));
        when(saleRepository.findPageForListing(eq(null), eq(PaymentType.CREDIT), eq(false),
                eq(SaleStatus.VOID), eq(AccountStatus.VOID), eq("%jose%"), any(Pageable.class)))
                .thenReturn(expected);

        Page<Sale> result = saleService.findPage(" José ", PaymentType.CREDIT, false, -1, 20);

        assertThat(result.getContent()).containsExactly(sale);
        verify(saleRepository).findPageForListing(eq(null), eq(PaymentType.CREDIT), eq(false),
                eq(SaleStatus.VOID), eq(AccountStatus.VOID), eq("%jose%"), any(Pageable.class));
    }

    @Test
    void voidSaleRestoresProductStockForRelatedItems() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale sale = new Sale();
        sale.setId(7L);
        sale.setStatus(SaleStatus.ACTIVE);

        Product firstProduct = new Product();
        firstProduct.setId(1L);
        firstProduct.setStockAvailable(3);
        SaleItem firstItem = new SaleItem();
        firstItem.setProduct(firstProduct);
        firstItem.setQuantity(2);

        Product secondProduct = new Product();
        secondProduct.setId(2L);
        secondProduct.setStockAvailable(0);
        SaleItem secondItem = new SaleItem();
        secondItem.setProduct(secondProduct);
        secondItem.setQuantity(5);

        when(saleRepository.findById(7L)).thenReturn(Optional.of(sale));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(7L)).thenReturn(List.of(firstItem, secondItem));

        saleService.voidSale(7L);

        assertThat(sale.getStatus()).isEqualTo(SaleStatus.VOID);
        verify(productRepository).incrementStock(1L, 2);
        verify(productRepository).incrementStock(2L, 5);
    }

    @Test
    void voidSaleAlsoVoidsRelatedCreditAccount() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale sale = new Sale();
        sale.setId(17L);
        sale.setStatus(SaleStatus.ACTIVE);
        sale.setPaymentType(PaymentType.CREDIT);

        CreditAccount account = new CreditAccount();
        account.setId(31L);
        account.setStatus(AccountStatus.OPEN);
        account.setBalance(new java.math.BigDecimal("1200.00"));

        CreditInstallment firstInstallment = new CreditInstallment();
        firstInstallment.setId(101L);
        firstInstallment.setStatus(InstallmentStatus.PENDING);
        firstInstallment.setPaidAmount(new java.math.BigDecimal("300.00"));

        CreditInstallment secondInstallment = new CreditInstallment();
        secondInstallment.setId(102L);
        secondInstallment.setStatus(InstallmentStatus.PARTIAL);
        secondInstallment.setPaidAmount(new java.math.BigDecimal("50.00"));

        when(saleRepository.findById(17L)).thenReturn(Optional.of(sale));
        when(creditAccountRepository.findBySale_Id(17L)).thenReturn(Optional.of(account));
        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(31L))
                .thenReturn(List.of(firstInstallment, secondInstallment));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(17L)).thenReturn(List.of());

        saleService.voidSale(17L);

        assertThat(sale.getStatus()).isEqualTo(SaleStatus.VOID);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.VOID);
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.VOID);
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.VOID);
        assertThat(firstInstallment.isVoided()).isTrue();
        assertThat(secondInstallment.isVoided()).isTrue();
        assertThat(firstInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void voidSaleAlsoVoidsRelatedCreditAccountWhenLegacySaleHasNoPaymentType() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale sale = new Sale();
        sale.setId(23L);
        sale.setStatus(SaleStatus.ACTIVE);

        CreditAccount account = new CreditAccount();
        account.setId(41L);
        account.setStatus(AccountStatus.OPEN);
        account.setBalance(new java.math.BigDecimal("900.00"));

        CreditInstallment installment = new CreditInstallment();
        installment.setId(301L);
        installment.setStatus(InstallmentStatus.PARTIAL);
        installment.setPaidAmount(new java.math.BigDecimal("120.00"));

        when(saleRepository.findById(23L)).thenReturn(Optional.of(sale));
        when(creditAccountRepository.findBySale_Id(23L)).thenReturn(Optional.of(account));
        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(41L))
                .thenReturn(List.of(installment));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(23L)).thenReturn(List.of());

        saleService.voidSale(23L);

        assertThat(sale.getStatus()).isEqualTo(SaleStatus.VOID);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.VOID);
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.VOID);
        assertThat(installment.isVoided()).isTrue();
    }

    @Test
    void voidSaleDoesNothingWhenSaleIsAlreadyVoid() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale sale = new Sale();
        sale.setId(8L);
        sale.setStatus(SaleStatus.VOID);

        when(saleRepository.findById(8L)).thenReturn(Optional.of(sale));

        saleService.voidSale(8L);

        verify(saleItemRepository, never()).findBySale_IdOrderByIdAsc(any());
        verify(productRepository, never()).incrementStock(any(), anyInt());
    }

    @Test
    void changeSellerUpdatesSaleAndRegistersAuditEntry() {
        Sale sale = new Sale();
        sale.setId(11L);
        sale.setStatus(SaleStatus.ACTIVE);

        User previousSeller = new User();
        previousSeller.setId(3L);
        previousSeller.setEmail("old@maidav.com");
        sale.setSeller(previousSeller);

        User newSeller = new User();
        newSeller.setId(5L);
        newSeller.setEmail("new@maidav.com");

        User changedBy = new User();
        changedBy.setId(1L);
        changedBy.setEmail("admin@maidav.com");

        when(saleRepository.findById(11L)).thenReturn(Optional.of(sale));

        Sale updatedSale = saleService.changeSeller(11L, newSeller, changedBy);

        assertThat(updatedSale.getSeller()).isEqualTo(newSeller);
        verify(saleRepository).save(sale);
        verify(saleSellerChangeRepository).save(any(SaleSellerChange.class));
    }

    @Test
    void changeSellerRejectsSameSeller() {
        Sale sale = new Sale();
        sale.setId(12L);
        sale.setStatus(SaleStatus.ACTIVE);

        User seller = new User();
        seller.setId(8L);
        seller.setEmail("seller@maidav.com");
        sale.setSeller(seller);

        User changedBy = new User();
        changedBy.setId(1L);

        when(saleRepository.findById(12L)).thenReturn(Optional.of(sale));

        assertThatThrownBy(() -> saleService.changeSeller(12L, seller, changedBy))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessage("La venta ya esta asignada a ese vendedor");
    }

    @Test
    void createSaleAllowsMonthlyFirstDueDateOnDayThirty() {
        Client client = new Client();
        client.setId(3L);
        User seller = new User();
        seller.setId(9L);
        Product product = new Product();
        product.setId(5L);
        product.setDescription("Tensiometro de muneca");
        product.setStockAvailable(10);
        when(productRepository.findById(5L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(115L);
            }
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Sale sale = saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 7, 20),
                LocalDate.of(2026, 7, 30),
                PaymentFrequency.MONTHLY,
                List.of("30"),
                BigDecimal.ZERO,
                4,
                List.of(new SaleItemInput(5L, 1, new BigDecimal("100000.00")))
        );
        assertThat(sale.getSaleNumber()).isEqualTo("V-000115");
        verify(productRepository).decrementStockIfAvailable(5L, 1);
        ArgumentCaptor<CreditInstallment> installmentsCaptor = ArgumentCaptor.forClass(CreditInstallment.class);
        verify(creditInstallmentRepository, times(4)).save(installmentsCaptor.capture());
        assertThat(installmentsCaptor.getAllValues())
                .extracting(CreditInstallment::getDueDate)
                .containsExactly(
                        LocalDate.of(2026, 7, 30),
                        LocalDate.of(2026, 8, 30),
                        LocalDate.of(2026, 9, 30),
                        LocalDate.of(2026, 10, 30)
                );
    }
    @Test
    void createSaleKeepsMonthlyDueDayAfterShortMonth() {
        Client client = new Client();
        client.setId(4L);
        User seller = new User();
        seller.setId(10L);
        Product product = new Product();
        product.setId(6L);
        product.setDescription("Colchon");
        product.setStockAvailable(5);
        when(productRepository.findById(6L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(116L);
            }
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));
        saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 12, 20),
                LocalDate.of(2026, 12, 30),
                PaymentFrequency.MONTHLY,
                List.of("30"),
                BigDecimal.ZERO,
                4,
                List.of(new SaleItemInput(6L, 1, new BigDecimal("80000.00")))
        );
        ArgumentCaptor<CreditInstallment> installmentsCaptor = ArgumentCaptor.forClass(CreditInstallment.class);
        verify(creditInstallmentRepository, times(4)).save(installmentsCaptor.capture());
        assertThat(installmentsCaptor.getAllValues())
                .extracting(CreditInstallment::getDueDate)
                .containsExactly(
                        LocalDate.of(2026, 12, 30),
                        LocalDate.of(2027, 1, 30),
                        LocalDate.of(2027, 2, 28),
                        LocalDate.of(2027, 3, 30)
                );
    }

    @Test
    void createSaleDoesNotPersistManualCashAmountsForDailyInstallments() {
        Client client = new Client();
        client.setId(15L);
        User seller = new User();
        seller.setId(16L);
        Product product = new Product();
        product.setId(17L);
        product.setDescription("Silla");
        product.setStockAvailable(4);
        when(productRepository.findById(17L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(119L);
            }
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));

        saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                null,
                LocalDate.of(2026, 8, 19),
                LocalDate.of(2026, 8, 20),
                PaymentFrequency.DAILY,
                List.of("WEDNESDAY"),
                BigDecimal.ZERO,
                2,
                List.of(new BigDecimal("1200.00"), new BigDecimal("1300.00")),
                List.of(new BigDecimal("900.00"), new BigDecimal("1000.00")),
                List.of(new SaleItemInput(17L, 1, new BigDecimal("2500.00")))
        );

        ArgumentCaptor<CreditInstallment> installmentsCaptor = ArgumentCaptor.forClass(CreditInstallment.class);
        verify(creditInstallmentRepository, times(2)).save(installmentsCaptor.capture());
        assertThat(installmentsCaptor.getAllValues())
                .extracting(CreditInstallment::getCashAmount)
                .containsOnlyNulls();
    }
    @Test
    void createSaleUsesManualInstallmentAmountsWhenProvided() {
        Client client = new Client();
        client.setId(5L);
        User seller = new User();
        seller.setId(11L);
        Product product = new Product();
        product.setId(7L);
        product.setDescription("Sillon");
        product.setStockAvailable(3);
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(117L);
            }
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));

        saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 8, 19),
                LocalDate.of(2026, 8, 26),
                PaymentFrequency.WEEKLY,
                List.of("WEDNESDAY"),
                BigDecimal.ZERO,
                3,
                List.of(new BigDecimal("1200.00"), new BigDecimal("1500.00"), new BigDecimal("2300.00")),
                List.of(new SaleItemInput(7L, 1, new BigDecimal("5000.00")))
        );

        ArgumentCaptor<CreditInstallment> installmentsCaptor = ArgumentCaptor.forClass(CreditInstallment.class);
        verify(creditInstallmentRepository, times(3)).save(installmentsCaptor.capture());
        assertThat(installmentsCaptor.getAllValues())
                .extracting(CreditInstallment::getAmount)
                .containsExactly(
                        new BigDecimal("1200.00"),
                        new BigDecimal("1500.00"),
                        new BigDecimal("2300.00")
                );
    }

    @ParameterizedTest
    @EnumSource(value = PaymentFrequency.class, names = {"DAILY", "WEEKLY", "MONTHLY"})
    void createSaleStoresManualCashAmountsOnlyForEligibleFrequencies(PaymentFrequency frequency) {
        Client client = new Client();
        User seller = new User();
        Product product = new Product();
        product.setId(7L);
        product.setStockAvailable(3);
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            saved.setId(117L);
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));

        saleService.createSale(
                client, seller, PaymentType.CREDIT, null,
                LocalDate.of(2026, 8, 19), LocalDate.of(2026, 8, 26),
                frequency, frequency == PaymentFrequency.MONTHLY ? List.of("26") : List.of("WEDNESDAY"),
                BigDecimal.ZERO, 2,
                List.of(new BigDecimal("1500.00"), new BigDecimal("1500.00")),
                List.of(new BigDecimal("1200.00"), new BigDecimal("1200.00")),
                List.of(new SaleItemInput(7L, 1, new BigDecimal("3000.00")))
        );

        ArgumentCaptor<CreditInstallment> captor = ArgumentCaptor.forClass(CreditInstallment.class);
        verify(creditInstallmentRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(installment -> {
            assertThat(installment.getAmount()).isEqualByComparingTo("1500.00");
            if (frequency == PaymentFrequency.DAILY) {
                assertThat(installment.getCashAmount()).isNull();
            } else {
                assertThat(installment.getCashAmount()).isEqualByComparingTo("1200.00");
            }
        });
    }

    @Test
    void createSaleUsesManualInstallmentsAsFinalCreditTotal() {
        Client client = new Client();
        client.setId(6L);
        User seller = new User();
        seller.setId(12L);
        Product product = new Product();
        product.setId(8L);
        product.setDescription("Mesa");
        product.setStockAvailable(2);
        when(productRepository.findById(8L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(118L);
            }
            return saved;
        });
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Sale sale = saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 8, 19),
                LocalDate.of(2026, 8, 26),
                PaymentFrequency.WEEKLY,
                List.of("WEDNESDAY"),
                BigDecimal.ZERO,
                2,
                List.of(new BigDecimal("1000.00"), new BigDecimal("1200.00")),
                List.of(new SaleItemInput(8L, 1, new BigDecimal("2500.00")))
        );

        assertThat(sale.getTotalAmount()).isEqualByComparingTo("2200.00");
        ArgumentCaptor<SaleItem> itemCaptor = ArgumentCaptor.forClass(SaleItem.class);
        verify(saleItemRepository).save(itemCaptor.capture());
        assertThat(itemCaptor.getValue().getUnitPrice()).isEqualByComparingTo("2200.00");
        ArgumentCaptor<CreditAccount> accountCaptor = ArgumentCaptor.forClass(CreditAccount.class);
        verify(creditAccountRepository, atLeastOnce()).save(accountCaptor.capture());
        assertThat(accountCaptor.getValue().getTotalAmount()).isEqualByComparingTo("2200.00");
    }

    @Test
    void createSaleRejectsMonthlyLongWhenCostIsBelowThreshold() {
        Client client = new Client();
        client.setId(7L);
        User seller = new User();
        seller.setId(13L);
        Product product = new Product();
        product.setId(9L);
        product.setDescription("Modulo");
        product.setStockAvailable(3);
        product.setCost(new BigDecimal("14000.00"));
        CompanySettings settings = new CompanySettings();
        settings.setCalcMesesLargo(8);
        settings.setCalcMonthlyLongMinCost(new BigDecimal("15000.00"));

        when(productRepository.findById(9L)).thenReturn(Optional.of(product));
        when(companySettingsService.getSettings()).thenReturn(settings);

        assertThatThrownBy(() -> saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 9, 11),
                LocalDate.of(2026, 10, 10),
                PaymentFrequency.MONTHLY,
                List.of("10"),
                BigDecimal.ZERO,
                8,
                List.of(new SaleItemInput(9L, 1, new BigDecimal("30000.00")))
        ))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessageContaining("8 cuotas");
    }

    @Test
    void createSaleAllowsMonthlyShortWhenCostIsBelowThreshold() {
        Client client = new Client();
        client.setId(8L);
        User seller = new User();
        seller.setId(14L);
        Product product = new Product();
        product.setId(10L);
        product.setDescription("Modulo");
        product.setStockAvailable(3);
        product.setCost(new BigDecimal("14000.00"));
        CompanySettings settings = new CompanySettings();
        settings.setCalcMesesLargo(8);
        settings.setCalcMonthlyLongMinCost(new BigDecimal("15000.00"));

        when(productRepository.findById(10L)).thenReturn(Optional.of(product));
        when(companySettingsService.getSettings()).thenReturn(settings);
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(119L);
            }
            return saved;
        });
        when(creditAccountRepository.save(any(CreditAccount.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(saleItemRepository.save(any(SaleItem.class))).thenAnswer(invocation -> invocation.getArgument(0));

        saleService.createSale(
                client,
                seller,
                PaymentType.CREDIT,
                LocalDate.of(2026, 9, 11),
                LocalDate.of(2026, 10, 10),
                PaymentFrequency.MONTHLY,
                List.of("10"),
                BigDecimal.ZERO,
                4,
                List.of(new SaleItemInput(10L, 1, new BigDecimal("30000.00")))
        );

        verify(creditInstallmentRepository, times(4)).save(any(CreditInstallment.class));
    }

    @Test
    void createSaleRejectsWhenAtomicStockReservationFails() {
        Client client = new Client();
        client.setId(9L);
        User seller = new User();
        seller.setId(15L);
        Product product = new Product();
        product.setId(11L);
        product.setDescription("Silla");
        product.setStockAvailable(1);

        when(productRepository.findById(11L)).thenReturn(Optional.of(product));
        when(productRepository.decrementStockIfAvailable(11L, 2)).thenReturn(0);

        assertThatThrownBy(() -> saleService.createSale(
                client,
                seller,
                PaymentType.CASH,
                LocalDate.of(2026, 10, 21),
                null,
                null,
                List.of(),
                BigDecimal.ZERO,
                null,
                List.of(new SaleItemInput(11L, 2, new BigDecimal("100.00")))
        ))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessage("Stock insuficiente para Silla");

        verify(saleRepository, never()).save(any(Sale.class));
        verify(saleItemRepository, never()).save(any(SaleItem.class));
    }

    @Test
    void createSaleReservesCombinedQuantityForRepeatedProductLines() {
        Client client = new Client();
        client.setId(10L);
        User seller = new User();
        seller.setId(16L);
        Product product = new Product();
        product.setId(12L);
        product.setDescription("Mesa");
        product.setStockAvailable(3);

        when(productRepository.findById(12L)).thenReturn(Optional.of(product));
        when(saleRepository.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(120L);
            }
            return saved;
        });

        saleService.createSale(
                client,
                seller,
                PaymentType.CASH,
                LocalDate.of(2026, 10, 21),
                null,
                null,
                List.of(),
                BigDecimal.ZERO,
                null,
                List.of(
                        new SaleItemInput(12L, 1, new BigDecimal("100.00")),
                        new SaleItemInput(12L, 2, new BigDecimal("100.00"))
                )
        );

        verify(productRepository).decrementStockIfAvailable(12L, 3);
    }

    @Test
    void updateSaleAppliesOnlyTheNetStockChangePerProduct() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "admin@maidav.com",
                        "secret",
                        List.of(() -> "ROLE_ADMIN")
                )
        );

        Sale sale = new Sale();
        sale.setId(13L);
        sale.setStatus(SaleStatus.ACTIVE);
        sale.setPaymentType(PaymentType.CASH);

        Product existingProduct = new Product();
        existingProduct.setId(13L);
        existingProduct.setDescription("Base");
        existingProduct.setActive(false);
        SaleItem existingItem = new SaleItem();
        existingItem.setProduct(existingProduct);
        existingItem.setQuantity(3);

        Product newProduct = new Product();
        newProduct.setId(14L);
        newProduct.setDescription("Respaldo");
        when(saleRepository.findById(13L)).thenReturn(Optional.of(sale));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(13L)).thenReturn(List.of(existingItem));
        when(productRepository.findById(13L)).thenReturn(Optional.of(existingProduct));
        when(productRepository.findById(14L)).thenReturn(Optional.of(newProduct));

        Client client = new Client();
        client.setId(11L);
        User seller = new User();
        seller.setId(17L);
        saleService.updateSale(
                13L,
                client,
                seller,
                PaymentType.CASH,
                LocalDate.of(2026, 10, 21),
                null,
                null,
                List.of(),
                BigDecimal.ZERO,
                null,
                List.of(
                        new SaleItemInput(13L, 1, new BigDecimal("100.00")),
                        new SaleItemInput(14L, 2, new BigDecimal("200.00"))
                )
        );

        verify(productRepository).incrementStock(13L, 2);
        verify(productRepository).decrementStockIfAvailable(14L, 2);
    }

    @Test
    void createSaleReturnsExistingSaleForRepeatedIdempotencyKey() {
        Sale existingSale = new Sale();
        existingSale.setId(121L);
        SaleIdempotencyKey requestKey = new SaleIdempotencyKey();
        requestKey.setSale(existingSale);
        String idempotencyKey = "9434e108-8208-4a7f-9408-ae4e4fd235f8";

        when(saleIdempotencyKeyRepository.findByUserIdAndIdempotencyKeyForUpdate(18L, idempotencyKey))
                .thenReturn(Optional.of(requestKey));

        Sale result = saleService.createSale(
                new Client(),
                new User(),
                PaymentType.CASH,
                null,
                LocalDate.of(2026, 10, 21),
                null,
                null,
                List.of(),
                BigDecimal.ZERO,
                null,
                null,
                null,
                List.of(),
                18L,
                idempotencyKey
        );

        assertThat(result).isSameAs(existingSale);
        verify(saleIdempotencyKeyRepository).insertIfAbsent(18L, idempotencyKey);
        verify(saleRepository, never()).save(any(Sale.class));
    }
}
