package com.sales.maidav.service.sale;

import com.sales.maidav.model.sale.AccountStatus;
import com.sales.maidav.model.sale.CreditAccount;
import com.sales.maidav.model.sale.CreditInstallment;
import com.sales.maidav.model.sale.CreditPayment;
import com.sales.maidav.model.sale.CreditPaymentAllocation;
import com.sales.maidav.model.sale.InstallmentStatus;
import com.sales.maidav.model.sale.PaymentCollectionMethod;
import com.sales.maidav.model.sale.PaymentFrequency;
import com.sales.maidav.model.sale.Sale;
import com.sales.maidav.model.sale.SaleStatus;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.model.settings.MoraNotificationTiming;
import com.sales.maidav.repository.sale.CreditAccountRepository;
import com.sales.maidav.repository.sale.CreditInstallmentRepository;
import com.sales.maidav.repository.sale.CreditPaymentRepository;
import com.sales.maidav.repository.sale.CreditPaymentAllocationRepository;
import com.sales.maidav.repository.sale.SaleItemRepository;
import com.sales.maidav.repository.user.UserRepository;
import com.sales.maidav.service.settings.CompanySettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreditAccountServiceImplTest {

    @Mock
    private jakarta.persistence.EntityManager entityManager;

    @Mock
    private CreditAccountRepository creditAccountRepository;

    @Mock
    private CreditInstallmentRepository creditInstallmentRepository;

    @Mock
    private CreditPaymentRepository creditPaymentRepository;

    @Mock
    private CreditPaymentAllocationRepository creditPaymentAllocationRepository;

    @Mock
    private SaleItemRepository saleItemRepository;

    @Mock
    private CompanySettingsService companySettingsService;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private CreditAccountServiceImpl service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("admin", "password", "ROLE_ADMIN")
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void paymentInDateUsesCashValueAndAppliesExcessOnNextInstallment() {
        CreditAccount account = account(1L, PaymentFrequency.WEEKLY, "2400.00");
        CreditInstallment firstInstallment = installment(account, 11L, 1, "1200.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 12L, 2, "1200.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = List.of(firstInstallment, secondInstallment);

        mockStatefulAccount(account, new ArrayList<>(installments), new ArrayList<>(), new BigDecimal("1.20"));

        service.registerPayment(1L, new BigDecimal("1500.00"), null, "tester", PaymentCollectionMethod.CASH);

        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(firstInstallment.getPaidAmount()).isEqualByComparingTo("1200.00");
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("500.00");
        assertThat(account.getBalance()).isEqualByComparingTo("700.00");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.OPEN);

        service.registerPayment(1L, new BigDecimal("500.00"), null, "tester", PaymentCollectionMethod.CASH);

        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("1200.00");
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.CLOSED);

        ArgumentCaptor<CreditPayment> paymentCaptor = ArgumentCaptor.forClass(CreditPayment.class);
        verify(creditPaymentRepository, times(2)).save(paymentCaptor.capture());
        List<CreditPayment> savedPayments = paymentCaptor.getAllValues();

        assertThat(savedPayments.get(0).getAmount()).isEqualByComparingTo("1500.00");
        assertThat(savedPayments.get(0).getImpactAmount()).isEqualByComparingTo("1700.00");
        assertThat(savedPayments.get(0).getAllocationSummary()).contains("Cuota #1: se aplican $ 1.000,00 y queda saldada");
        assertThat(savedPayments.get(0).getAllocationSummary()).contains("Cuota #2: recibe $ 500,00 por saldo a favor y quedan $ 700,00 pendientes");
        assertThat(savedPayments.get(1).getAmount()).isEqualByComparingTo("500.00");
        assertThat(savedPayments.get(1).getImpactAmount()).isEqualByComparingTo("700.00");
        assertThat(savedPayments.get(1).getAllocationSummary()).contains("Cuota #2: se aplican $ 500,00 y queda saldada");

        ArgumentCaptor<Iterable<CreditPaymentAllocation>> allocationCaptor = ArgumentCaptor.forClass(Iterable.class);
        verify(creditPaymentAllocationRepository, times(2)).saveAll(allocationCaptor.capture());
        List<CreditPaymentAllocation> firstAllocations = new ArrayList<>();
        allocationCaptor.getAllValues().getFirst().forEach(firstAllocations::add);
        assertThat(firstAllocations).hasSize(2);
        assertThat(firstAllocations.getFirst().getCollectedAmount()).isEqualByComparingTo("1000.00");
        assertThat(firstAllocations.getFirst().getImpactAmount()).isEqualByComparingTo("1200.00");
        assertThat(firstAllocations.getFirst().isVerified()).isTrue();
        assertThat(firstAllocations.get(1).getCollectedAmount()).isEqualByComparingTo("500.00");
        assertThat(firstAllocations.get(1).getImpactAmount()).isEqualByComparingTo("500.00");
    }

    @Test
    void mixedPartialPaymentsReduceBothBalancesAndCashRemainderSettlesInstallment() {
        CreditAccount account = account(901L, PaymentFrequency.WEEKLY, "2300.00");
        CreditInstallment installment = installment(account, 9011L, 1, "2300.00", LocalDate.now().plusDays(1));
        installment.setCashAmount(new BigDecimal("1850.00"));
        mockStatefulAccount(account, new ArrayList<>(List.of(installment)), new ArrayList<>(), new BigDecimal("1.26"));

        service.registerPayment(901L, new BigDecimal("500.00"), List.of(9011L), "tester", PaymentCollectionMethod.BANK, null);
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("500.00");
        assertThat(service.getAppliedCashAmounts(901L).get(9011L)).isEqualByComparingTo("500.00");

        service.registerPayment(901L, new BigDecimal("700.00"), List.of(9011L), "tester", PaymentCollectionMethod.CASH, null);
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("1200.00");
        assertThat(service.getAppliedCashAmounts(901L).get(9011L)).isEqualByComparingTo("1200.00");

        service.registerPayment(901L, new BigDecimal("650.00"), List.of(9011L), "tester", PaymentCollectionMethod.CASH, null);
        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void paymentAfterDueDateUsesFinancedValue() {
        CreditAccount account = account(2L, PaymentFrequency.WEEKLY, "1200.00");
        CreditInstallment installment = installment(account, 21L, 1, "1200.00", LocalDate.now().minusDays(1));
        List<CreditInstallment> installments = List.of(installment);

        mockAccount(account, installments, new BigDecimal("1.20"));

        CreditPayment payment = service.registerPayment(
                2L,
                new BigDecimal("1000.00"),
                null,
                "tester",
                PaymentCollectionMethod.CASH,
                null
        );

        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("1000.00");
        assertThat(account.getBalance()).isEqualByComparingTo("200.00");
        assertThat(payment.getImpactAmount()).isEqualByComparingTo("1000.00");
        assertThat(payment.getAllocationSummary()).contains("Cuota #1: se aplican $ 1.000,00 y quedan $ 200,00 pendientes (valor financiado)");
    }

    @Test
    void partialCashPaymentDeductsCollectedAmountAndReconcilesFinalPayment() {
        CreditAccount account = account(200L, PaymentFrequency.WEEKLY, "32700.00");
        CreditInstallment installment = installment(account, 2001L, 1, "32700.00", LocalDate.now().plusDays(1));
        mockStatefulAccount(account, new ArrayList<>(List.of(installment)), new ArrayList<>(), new BigDecimal("1.26"));

        CreditPayment partialPayment = service.registerPayment(
                200L, new BigDecimal("12000.00"), null, "tester", PaymentCollectionMethod.CASH, null);

        assertThat(partialPayment.getImpactAmount()).isEqualByComparingTo("12000.00");
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("12000.00");
        assertThat(account.getBalance()).isEqualByComparingTo("20700.00");

        CreditPayment finalPayment = service.registerPayment(
                200L, new BigDecimal("14000.00"), null, "tester", PaymentCollectionMethod.CASH, null);

        assertThat(finalPayment.getImpactAmount()).isEqualByComparingTo("20700.00");
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("32700.00");
        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.CLOSED);
    }

    @Test
    void paymentInDateWithBankUsesFinancedValue() {
        CreditAccount account = account(22L, PaymentFrequency.WEEKLY, "1200.00");
        CreditInstallment installment = installment(account, 221L, 1, "1200.00", LocalDate.now());
        List<CreditInstallment> installments = List.of(installment);

        mockAccount(account, installments, new BigDecimal("1.20"));

        CreditPayment payment = service.registerPayment(
                22L,
                new BigDecimal("1000.00"),
                null,
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("1000.00");
        assertThat(account.getBalance()).isEqualByComparingTo("200.00");
        assertThat(payment.getImpactAmount()).isEqualByComparingTo("1000.00");
        assertThat(payment.getAllocationSummary()).contains("Cuota #1: se aplican $ 1.000,00 y quedan $ 200,00 pendientes (valor financiado)");
    }

    @Test
    void selectedInstallmentStillCarriesExcessToNextInstallment() {
        CreditAccount account = account(4L, PaymentFrequency.WEEKLY, "1200.00");
        CreditInstallment firstInstallment = installment(account, 41L, 1, "480.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 42L, 2, "480.00", LocalDate.now().plusWeeks(1));
        CreditInstallment thirdInstallment = installment(account, 43L, 3, "240.00", LocalDate.now().plusWeeks(2));
        List<CreditInstallment> installments = List.of(firstInstallment, secondInstallment, thirdInstallment);

        mockAccount(account, installments, new BigDecimal("1.20"));

        service.registerPayment(
                4L,
                new BigDecimal("1000.00"),
                List.of(41L),
                "tester",
                PaymentCollectionMethod.CASH,
                null
        );

        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(firstInstallment.getPaidAmount()).isEqualByComparingTo("480.00");
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("480.00");
        assertThat(thirdInstallment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(thirdInstallment.getPaidAmount()).isEqualByComparingTo("120.00");
        assertThat(account.getBalance()).isEqualByComparingTo("120.00");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.OPEN);
    }

    @Test
    void cashPaymentAcrossSelectedManualCashInstallmentsUsesEachManualValue() {
        CreditAccount account = account(25L, PaymentFrequency.WEEKLY, "60000.00");
        CreditInstallment overdueInstallment = installment(account, 251L, 1, "15000.00", LocalDate.now().minusDays(1));
        CreditInstallment secondInstallment = installment(account, 252L, 2, "15000.00", LocalDate.now());
        CreditInstallment thirdInstallment = installment(account, 253L, 3, "15000.00", LocalDate.now().plusWeeks(1));
        CreditInstallment fourthInstallment = installment(account, 254L, 4, "15000.00", LocalDate.now().plusWeeks(2));
        secondInstallment.setCashAmount(new BigDecimal("100.00"));
        thirdInstallment.setCashAmount(new BigDecimal("100.00"));
        fourthInstallment.setCashAmount(new BigDecimal("100.00"));
        List<CreditInstallment> installments = List.of(
                overdueInstallment,
                secondInstallment,
                thirdInstallment,
                fourthInstallment
        );

        mockAccount(account, installments, new BigDecimal("1.20"));

        CreditPayment payment = service.registerPayment(
                25L,
                new BigDecimal("300.00"),
                List.of(252L, 253L, 254L),
                "tester",
                PaymentCollectionMethod.CASH,
                null
        );

        assertThat(overdueInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("15000.00");
        assertThat(thirdInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(thirdInstallment.getPaidAmount()).isEqualByComparingTo("15000.00");
        assertThat(fourthInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(fourthInstallment.getPaidAmount()).isEqualByComparingTo("15000.00");
        assertThat(account.getBalance()).isEqualByComparingTo("15000.00");
        assertThat(payment.getAmount()).isEqualByComparingTo("300.00");
        assertThat(payment.getImpactAmount()).isEqualByComparingTo("45000.00");
        assertThat(payment.getAllocationSummary()).contains("Cuota #2: se aplican $ 100,00 y queda saldada");
        assertThat(payment.getAllocationSummary()).contains("Cuota #3: se aplican $ 100,00 y queda saldada");
        assertThat(payment.getAllocationSummary()).contains("Cuota #4: se aplican $ 100,00 y queda saldada");
        assertThat(payment.getAllocationSummary()).doesNotContain("saldo a favor");
    }

    @Test
    void selectedCashPaymentUsesCashValueOnlyOnInstallmentDueToday() {
        CreditAccount account = account(178L, PaymentFrequency.WEEKLY, "62250.00");
        CreditInstallment firstInstallment = installment(account, 2255L, 1, "20750.00", LocalDate.now().minusWeeks(2));
        CreditInstallment secondInstallment = installment(account, 2256L, 2, "20750.00", LocalDate.now().minusWeeks(1));
        CreditInstallment thirdInstallment = installment(account, 2257L, 3, "20750.00", LocalDate.now());
        List<CreditInstallment> installments = List.of(firstInstallment, secondInstallment, thirdInstallment);

        mockAccount(account, installments, new BigDecimal("1.26"));

        CreditPayment payment = service.registerPayment(
                178L,
                new BigDecimal("58000.00"),
                List.of(2255L, 2256L, 2257L),
                "tester",
                PaymentCollectionMethod.CASH,
                null
        );

        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(firstInstallment.getPaidAmount()).isEqualByComparingTo("20750.00");
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("20750.00");
        assertThat(thirdInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(thirdInstallment.getPaidAmount()).isEqualByComparingTo("20750.00");
        assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        assertThat(payment.getAmount()).isEqualByComparingTo("58000.00");
        assertThat(payment.getImpactAmount()).isEqualByComparingTo("62250.00");
        assertThat(payment.getAllocationSummary()).contains("Cuota #1: se aplican $ 20.750,00 y queda saldada (valor financiado)");
        assertThat(payment.getAllocationSummary()).contains("Cuota #2: se aplican $ 20.750,00 y queda saldada (valor financiado)");
        assertThat(payment.getAllocationSummary()).contains("Cuota #3: se aplican $ 16.500,00 y queda saldada (valor contado)");
        assertThat(payment.getAllocationSummary()).doesNotContain("saldo a favor");
    }

    @Test
    void dailyPlanNeverUsesCashValue() {
        CreditAccount account = account(3L, PaymentFrequency.DAILY, "1200.00");
        CreditInstallment installment = installment(account, 31L, 1, "1200.00", LocalDate.now().plusDays(1));
        List<CreditInstallment> installments = List.of(installment);

        mockAccount(account, installments, new BigDecimal("1.20"));

        CreditPayment payment = service.registerPayment(
                3L,
                new BigDecimal("1000.00"),
                null,
                "tester",
                PaymentCollectionMethod.CASH,
                null
        );

        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(installment.getPaidAmount()).isEqualByComparingTo("1000.00");
        assertThat(account.getBalance()).isEqualByComparingTo("200.00");
        assertThat(payment.getImpactAmount()).isEqualByComparingTo("1000.00");
        assertThat(payment.getAllocationSummary()).contains("Cuota #1: se aplican $ 1.000,00 y quedan $ 200,00 pendientes (valor financiado)");
    }

    @Test
    void carryForwardAmountsOnlyIncludeAmountsTransferredToNextInstallment() {
        CreditAccount account = account(33L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment firstInstallment = installment(account, 331L, 1, "100.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 332L, 2, "100.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = List.of(firstInstallment, secondInstallment);
        List<CreditPayment> payments = new ArrayList<>();
        CompanySettings settings = new CompanySettings();
        settings.setCalcRecargo(new BigDecimal("1.20"));

        AtomicLong nextPaymentId = new AtomicLong(1L);
        lenient().when(creditAccountRepository.findById(account.getId())).thenReturn(Optional.of(account));
        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(account.getId())).thenReturn(installments);
        when(creditPaymentRepository.findByAccount_IdOrderByPaidAtAscIdAsc(account.getId())).thenAnswer(invocation -> payments.stream()
                .sorted(Comparator.comparing(CreditPayment::getPaidAt)
                        .thenComparing(CreditPayment::getId, Comparator.nullsLast(Long::compareTo)))
                .toList());
        when(creditPaymentRepository.save(any(CreditPayment.class))).thenAnswer(invocation -> {
            CreditPayment payment = invocation.getArgument(0);
            if (payment.getId() == null) {
                payment.setId(nextPaymentId.getAndIncrement());
            }
            payments.add(payment);
            return payment;
        });
        when(companySettingsService.getSettings()).thenReturn(settings);

        service.registerPayment(
                33L,
                new BigDecimal("150.00"),
                null,
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        Map<Long, BigDecimal> carryForwardAmounts = service.getAppliedCarryForwardAmounts(33L);

        assertThat(carryForwardAmounts).containsEntry(332L, new BigDecimal("50.00"));
        assertThat(carryForwardAmounts).doesNotContainKey(331L);
    }

    @Test
    void recalculateAccountStateKeepsOldPaymentsOnHistoricalInstallmentUntilItsReversal() throws Exception {
        CreditAccount account = account(44L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment originalInstallment = installment(account, 441L, 1, "100.00", LocalDate.now());
        originalInstallment.setVoided(true);
        originalInstallment.setStatus(InstallmentStatus.VOID);

        CreditInstallment restoredInstallment = installment(account, 442L, 1, "100.00", LocalDate.now());
        restoredInstallment.setRestoredFromInstallmentId(441L);
        CreditInstallment secondInstallment = installment(account, 443L, 2, "100.00", LocalDate.now().plusWeeks(1));

        List<CreditInstallment> installments = List.of(originalInstallment, restoredInstallment, secondInstallment);
        List<CreditPayment> payments = List.of(
                payment(account, 1L, "40.00", "40.00", LocalDate.now().minusDays(1), PaymentCollectionMethod.BANK),
                reversalPayment(account, 2L, LocalDate.now(), 442L)
        );

        CompanySettings settings = new CompanySettings();
        settings.setCalcRecargo(new BigDecimal("1.20"));

        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(account.getId())).thenReturn(installments);
        when(creditPaymentRepository.findByAccount_IdOrderByPaidAtAscIdAsc(account.getId())).thenReturn(payments);
        when(companySettingsService.getSettings()).thenReturn(settings);

        invokeRecalculateAccountState(account);

        assertThat(restoredInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(restoredInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
    }

    @Test
    void replayDoesNotCertifyChangedHistoricalAllocation() throws Exception {
        CreditAccount account = account(90L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment first = installment(account, 901L, 1, "100.00", LocalDate.now());
        CreditInstallment second = installment(account, 902L, 2, "100.00", LocalDate.now().plusWeeks(1));
        first.setPaidAmount(new BigDecimal("50.00"));
        first.setStatus(InstallmentStatus.PARTIAL);
        second.setPaidAmount(new BigDecimal("10.00"));
        second.setStatus(InstallmentStatus.PARTIAL);
        CreditPayment firstPayment = payment(account, 91L, "40.00", "50.00", LocalDate.now(), PaymentCollectionMethod.BANK);
        CreditPayment secondPayment = payment(account, 92L, "10.00", "10.00", LocalDate.now(), PaymentCollectionMethod.BANK);
        CreditPaymentAllocation previous = new CreditPaymentAllocation();
        previous.setAccount(account);
        previous.setPayment(firstPayment);
        previous.setInstallment(first);
        previous.setCollectedAmount(new BigDecimal("40.00"));
        previous.setImpactAmount(new BigDecimal("50.00"));
        previous.setVerified(true);

        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(90L)).thenReturn(List.of(first, second));
        when(creditPaymentRepository.findByAccount_IdOrderByPaidAtAscIdAsc(90L))
                .thenReturn(List.of(firstPayment, secondPayment));
        when(creditPaymentAllocationRepository.findByAccount_Id(90L)).thenReturn(List.of(previous));
        CompanySettings settings = new CompanySettings();
        settings.setCalcRecargo(new BigDecimal("1.20"));
        when(companySettingsService.getSettings()).thenReturn(settings);

        invokeRecalculateAccountState(account);

        ArgumentCaptor<Iterable<CreditPaymentAllocation>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(creditPaymentAllocationRepository).saveAll(captor.capture());
        List<CreditPaymentAllocation> current = new ArrayList<>();
        captor.getValue().forEach(current::add);
        assertThat(current).hasSize(2);
        assertThat(current).allMatch(allocation -> !allocation.isVerified());
        assertThat(first.getPaidAmount()).isEqualByComparingTo("50.00");
        assertThat(second.getPaidAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void voidingInstallmentOnlyReversesSelectedInstallmentImpact() {
        CreditAccount account = account(45L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment firstInstallment = installment(account, 451L, 1, "100.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 452L, 2, "100.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = new ArrayList<>(List.of(firstInstallment, secondInstallment));
        List<CreditPayment> payments = new ArrayList<>();

        mockStatefulAccount(account, installments, payments, new BigDecimal("1.20"));

        service.registerPayment(
                45L,
                new BigDecimal("150.00"),
                null,
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        service.voidInstallment(45L, 451L, "tester", "anulacion con saldo a favor");

        CreditInstallment restoredFirstInstallment = installments.stream()
                .filter(installment -> Long.valueOf(451L).equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        assertThat(restoredFirstInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(restoredFirstInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(secondInstallment.getPaidAmount()).isEqualByComparingTo("50.00");
        assertThat(secondInstallment.getStatus()).isEqualTo(InstallmentStatus.PARTIAL);
        assertThat(account.getBalance()).isEqualByComparingTo("150.00");
        assertThat(payments).filteredOn(CreditPayment::isReversal).hasSize(1);
    }

    @Test
    void voidingSecondInstallmentDoesNotUndoPreviousInstallmentPayment() {
        CreditAccount account = account(46L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment firstInstallment = installment(account, 461L, 1, "100.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 462L, 2, "100.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = new ArrayList<>(List.of(firstInstallment, secondInstallment));
        List<CreditPayment> payments = new ArrayList<>();

        mockStatefulAccount(account, installments, payments, new BigDecimal("1.20"));

        service.registerPayment(
                46L,
                new BigDecimal("150.00"),
                null,
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        service.voidInstallment(46L, 462L, "tester", "anulacion cuota 2");

        CreditInstallment restoredSecondInstallment = installments.stream()
                .filter(installment -> Long.valueOf(462L).equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        assertThat(firstInstallment.getPaidAmount()).isEqualByComparingTo("100.00");
        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(restoredSecondInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(restoredSecondInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(account.getBalance()).isEqualByComparingTo("100.00");
        assertThat(payments).filteredOn(CreditPayment::isReversal).hasSize(1);
    }

    @Test
    void voidingLegacyManualCashPaymentUsesAllocationSummarySelectedInstallments() {
        CreditAccount account = account(27L, PaymentFrequency.MONTHLY, "40000.00");
        account.setAccountNumber("C-000027");
        account.setBalance(new BigDecimal("10000.00"));
        CreditInstallment firstInstallment = installment(account, 792L, 1, "10000.00", LocalDate.now().minusDays(7));
        CreditInstallment secondInstallment = installment(account, 793L, 2, "10000.00", LocalDate.now().plusDays(24));
        CreditInstallment thirdInstallment = installment(account, 794L, 3, "10000.00", LocalDate.now().plusDays(55));
        CreditInstallment fourthInstallment = installment(account, 795L, 4, "10000.00", LocalDate.now().plusDays(85));
        List.of(firstInstallment, secondInstallment, thirdInstallment, fourthInstallment)
                .forEach(installment -> installment.setCashAmount(new BigDecimal("2000.00")));
        List.of(secondInstallment, thirdInstallment, fourthInstallment).forEach(installment -> {
            installment.setPaidAmount(new BigDecimal("10000.00"));
            installment.setStatus(InstallmentStatus.PAID);
            installment.setPaidAt(LocalDate.now());
        });
        List<CreditInstallment> installments = new ArrayList<>(List.of(
                firstInstallment,
                secondInstallment,
                thirdInstallment,
                fourthInstallment
        ));
        CreditPayment legacyPayment = payment(
                account,
                335L,
                "6000.00",
                "30000.00",
                LocalDate.now(),
                PaymentCollectionMethod.CASH
        );
        legacyPayment.setAllocationSummary(
                "Cuota #2: se aplican $ 2.000,00 y queda saldada (valor contado) | "
                        + "Cuota #3: se aplican $ 2.000,00 y queda saldada (valor contado) | "
                        + "Cuota #4: se aplican $ 2.000,00 y queda saldada (valor contado)"
        );
        List<CreditPayment> payments = new ArrayList<>(List.of(legacyPayment));

        mockStatefulAccount(account, installments, payments, new BigDecimal("1.20"));

        service.voidInstallment(27L, 793L, "admin", "anulacion cuota 2");

        CreditInstallment restoredSecondInstallment = installments.stream()
                .filter(installment -> Long.valueOf(793L).equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        assertThat(restoredSecondInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(restoredSecondInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(firstInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(thirdInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(fourthInstallment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        assertThat(payments).filteredOn(CreditPayment::isReversal).hasSize(1);
    }

    @Test
    void nonAdminCannotVoidImpactedInstallment() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("seller", "password", "ROLE_SELLER")
        );
        CreditAccount account = account(47L, PaymentFrequency.WEEKLY, "100.00");
        CreditInstallment installment = installment(account, 471L, 1, "100.00", LocalDate.now());
        installment.setPaidAmount(new BigDecimal("100.00"));
        installment.setStatus(InstallmentStatus.PAID);

        assertThatThrownBy(() -> service.voidInstallment(47L, 471L, "seller", "sin permiso"))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessageContaining("Solo el administrador puede anular cuotas");
    }

    @Test
    void voidingRestoredInstallmentWithoutNewPaymentIsRejected() {
        CreditAccount account = account(5L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment originalInstallment = installment(account, 51L, 1, "100.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 52L, 2, "100.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = new ArrayList<>(List.of(originalInstallment, secondInstallment));
        List<CreditPayment> payments = new ArrayList<>();

        mockStatefulAccount(account, installments, payments, new BigDecimal("1.20"));

        service.registerPayment(
                5L,
                new BigDecimal("100.00"),
                List.of(51L),
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        service.voidInstallment(5L, 51L, "tester", "primera anulacion");

        CreditInstallment firstRestoredInstallment = installments.stream()
                .filter(installment -> Long.valueOf(51L).equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        assertThatThrownBy(() -> service.voidInstallment(5L, firstRestoredInstallment.getId(), "tester", "segunda anulacion"))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessageContaining("Solo se pueden anular cuotas con pagos aplicados");

        assertThat(firstRestoredInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(firstRestoredInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(payments).filteredOn(CreditPayment::isReversal).hasSize(1);
    }

    @Test
    void voidingRestoredInstallmentAfterNewPaymentCreatesNextRestoration() {
        CreditAccount account = account(55L, PaymentFrequency.WEEKLY, "200.00");
        CreditInstallment originalInstallment = installment(account, 551L, 1, "100.00", LocalDate.now());
        CreditInstallment secondInstallment = installment(account, 552L, 2, "100.00", LocalDate.now().plusWeeks(1));
        List<CreditInstallment> installments = new ArrayList<>(List.of(originalInstallment, secondInstallment));
        List<CreditPayment> payments = new ArrayList<>();

        mockStatefulAccount(account, installments, payments, new BigDecimal("1.20"));

        service.registerPayment(
                55L,
                new BigDecimal("100.00"),
                List.of(551L),
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        service.voidInstallment(55L, 551L, "tester", "primera anulacion");

        CreditInstallment firstRestoredInstallment = installments.stream()
                .filter(installment -> Long.valueOf(551L).equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        service.registerPayment(
                55L,
                new BigDecimal("100.00"),
                List.of(firstRestoredInstallment.getId()),
                "tester",
                PaymentCollectionMethod.BANK,
                null
        );

        service.voidInstallment(55L, firstRestoredInstallment.getId(), "tester", "segunda anulacion");

        CreditInstallment latestRestoredInstallment = installments.stream()
                .filter(installment -> firstRestoredInstallment.getId().equals(installment.getRestoredFromInstallmentId()))
                .filter(installment -> !installment.isVoided())
                .findFirst()
                .orElseThrow();

        assertThat(latestRestoredInstallment.getStatus()).isEqualTo(InstallmentStatus.PENDING);
        assertThat(latestRestoredInstallment.getPaidAmount()).isEqualByComparingTo("0.00");
        assertThat(account.getTotalAmount()).isEqualByComparingTo("200.00");
        assertThat(account.getBalance()).isEqualByComparingTo("200.00");
        assertThat(payments).filteredOn(CreditPayment::isReversal).hasSize(2);
    }

    @Test
    void findBySaleIdRejectsAccountsFromVoidedSales() {
        Sale sale = new Sale();
        sale.setId(88L);
        sale.setStatus(SaleStatus.VOID);

        CreditAccount account = account(6L, PaymentFrequency.WEEKLY, "500.00");
        account.setSale(sale);

        when(creditAccountRepository.findBySale_Id(88L)).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> service.findBySaleId(88L))
                .isInstanceOf(InvalidSaleException.class)
                .hasMessageContaining("venta anulada");
    }

    @Test
    void findAllSkipsAccountsFromVoidedSales() {
        CreditAccount activeAccount = account(7L, PaymentFrequency.WEEKLY, "500.00");
        Sale activeSale = new Sale();
        activeSale.setId(91L);
        activeSale.setStatus(SaleStatus.ACTIVE);
        activeAccount.setSale(activeSale);

        CreditAccount hiddenAccount = account(8L, PaymentFrequency.WEEKLY, "500.00");
        Sale voidedSale = new Sale();
        voidedSale.setId(92L);
        voidedSale.setStatus(SaleStatus.VOID);
        hiddenAccount.setSale(voidedSale);

        when(creditAccountRepository.findAll()).thenReturn(List.of(activeAccount, hiddenAccount));

        List<CreditAccount> accounts = service.findAll();

        assertThat(accounts).containsExactly(activeAccount);
    }

    @Test
    void countMoroseClientsIgnoresAccountsFromVoidedSales() {
        CreditAccount visibleAccount = account(9L, PaymentFrequency.WEEKLY, "500.00");
        Sale activeSale = new Sale();
        activeSale.setId(101L);
        activeSale.setStatus(SaleStatus.ACTIVE);
        visibleAccount.setSale(activeSale);
        visibleAccount.setClient(new com.sales.maidav.model.client.Client());
        visibleAccount.getClient().setId(201L);

        CreditAccount hiddenAccount = account(10L, PaymentFrequency.WEEKLY, "500.00");
        Sale voidedSale = new Sale();
        voidedSale.setId(102L);
        voidedSale.setStatus(SaleStatus.VOID);
        hiddenAccount.setSale(voidedSale);
        hiddenAccount.setClient(new com.sales.maidav.model.client.Client());
        hiddenAccount.getClient().setId(202L);

        CreditInstallment visibleInstallment = installment(visibleAccount, 401L, 1, "100.00", LocalDate.now().minusDays(1));
        CreditInstallment hiddenInstallment = installment(hiddenAccount, 402L, 1, "100.00", LocalDate.now().minusDays(1));

        when(creditInstallmentRepository.findByStatusInAndDueDateBefore(
                List.of(InstallmentStatus.PENDING, InstallmentStatus.PARTIAL),
                LocalDate.now()
        )).thenReturn(List.of(visibleInstallment, hiddenInstallment));

        long moroseClients = service.countMoroseClients();

        assertThat(moroseClients).isEqualTo(1);
    }

    @Test
    void moraWarningHighlightsInstallmentBeforeDueDateWithinConfiguredRange() {
        CreditAccount account = account(61L, PaymentFrequency.WEEKLY, "1200.00");
        account.setAccountNumber("CC-61");
        Sale sale = new Sale();
        sale.setId(6101L);
        account.setSale(sale);
        CreditInstallment installment = installment(account, 611L, 3, "1200.00", LocalDate.now().plusDays(2));
        mockAccount(account, List.of(installment), new BigDecimal("1.20"));
        when(saleItemRepository.findBySale_IdOrderByIdAsc(6101L)).thenReturn(List.of(
                saleItem(sale, "Licuadora", 1),
                saleItem(sale, "Vaso termico", 2)
        ));

        MoraWarningInfo warning = service.getMoraWarning(61L);

        assertThat(warning.configured()).isTrue();
        assertThat(warning.highlighted()).isTrue();
        assertThat(warning.installmentNumber()).isEqualTo(3);
        assertThat(warning.daysUntilDue()).isEqualTo(2);
        assertThat(warning.actionLabel()).isEqualTo("AVISAR VENCIMIENTO");
        assertThat(warning.priority()).isEqualTo(2);
        assertThat(warning.whatsappUrl()).contains("https://wa.me/541122334455?text=");
        assertThat(warning.message()).contains("Juan Perez");
        assertThat(warning.message()).contains("cuota #3");
        assertThat(warning.message()).contains("$ 1.200,00");
        assertThat(warning.message()).contains("Licuadora");
        assertThat(warning.message()).contains("2 x Vaso termico");
    }

    @Test
    void moraWarningHighlightsInstallmentAfterDueDateWithinConfiguredRange() {
        CreditAccount account = account(62L, PaymentFrequency.WEEKLY, "900.00");
        CreditInstallment installment = installment(account, 621L, 1, "900.00", LocalDate.now().minusDays(1));
        mockAccount(account, List.of(installment), new BigDecimal("1.20"));

        CompanySettings settings = companySettingsService.getSettings();
        settings.setMoraNoticeTiming(MoraNotificationTiming.AFTER_DUE_DATE);
        settings.setMoraNoticeDays(2);
        when(companySettingsService.getSettings()).thenReturn(settings);

        MoraWarningInfo warning = service.getMoraWarning(62L);

        assertThat(warning.highlighted()).isTrue();
        assertThat(warning.daysOverdue()).isEqualTo(1);
        assertThat(warning.pendingAmount()).isEqualByComparingTo("900.00");
        assertThat(warning.actionLabel()).isEqualTo("AVISAR MORA");
        assertThat(warning.priority()).isEqualTo(3);
    }

    @Test
    void moraWarningUsesRedStateOnDueDateEvenIfPrewarningRangeIsActive() {
        CreditAccount account = account(64L, PaymentFrequency.WEEKLY, "950.00");
        CreditInstallment installment = installment(account, 641L, 1, "950.00", LocalDate.now());
        mockAccount(account, List.of(installment), new BigDecimal("1.20"));

        MoraWarningInfo warning = service.getMoraWarning(64L);

        assertThat(warning.highlighted()).isTrue();
        assertThat(warning.daysOverdue()).isEqualTo(0);
        assertThat(warning.actionLabel()).isEqualTo("AVISAR MORA");
        assertThat(warning.priority()).isEqualTo(3);
    }

    @Test
    void moraWarningStaysNeutralWhenNoInstallmentFallsInsideConfiguredRange() {
        CreditAccount account = account(63L, PaymentFrequency.WEEKLY, "700.00");
        CreditInstallment installment = installment(account, 631L, 1, "700.00", LocalDate.now().plusDays(10));
        mockAccount(account, List.of(installment), new BigDecimal("1.20"));

        MoraWarningInfo warning = service.getMoraWarning(63L);

        assertThat(warning.configured()).isTrue();
        assertThat(warning.hasPendingInstallment()).isTrue();
        assertThat(warning.highlighted()).isFalse();
        assertThat(warning.actionLabel()).isEqualTo("CUOTA AL DIA");
        assertThat(warning.priority()).isEqualTo(1);
        assertThat(warning.tooltip()).contains("fuera del rango");
    }

    private void mockAccount(CreditAccount account, List<CreditInstallment> installments, BigDecimal recargo) {
        CompanySettings settings = new CompanySettings();
        settings.setCalcRecargo(recargo);
        settings.setMoraNoticeTemplate("Hola {CLIENTE}, le recordamos que la cuota {CUOTA} con vencimiento el {FECHA_VENCIMIENTO} se encuentra pendiente de pago por {IMPORTE}. Productos: {PRODUCTOS}.");
        settings.setMoraNoticeDays(2);
        settings.setMoraNoticeTiming(MoraNotificationTiming.BEFORE_DUE_DATE);

        lenient().when(creditAccountRepository.findById(account.getId())).thenReturn(Optional.of(account));
        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(account.getId())).thenReturn(installments);
        when(companySettingsService.getSettings()).thenReturn(settings);
        lenient().when(creditPaymentRepository.save(any(CreditPayment.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void mockStatefulAccount(CreditAccount account,
                                     List<CreditInstallment> installments,
                                     List<CreditPayment> payments,
                                     BigDecimal recargo) {
        CompanySettings settings = new CompanySettings();
        settings.setCalcRecargo(recargo);
        settings.setMoraNoticeTemplate("Hola {CLIENTE}, cuota {CUOTA}, importe {IMPORTE}, productos: {PRODUCTOS}");
        settings.setMoraNoticeDays(2);
        settings.setMoraNoticeTiming(MoraNotificationTiming.BEFORE_DUE_DATE);

        AtomicLong nextInstallmentId = new AtomicLong(
                installments.stream()
                        .map(CreditInstallment::getId)
                        .filter(id -> id != null)
                        .max(Long::compareTo)
                        .orElse(0L) + 1
        );
        AtomicLong nextPaymentId = new AtomicLong(
                payments.stream()
                        .map(CreditPayment::getId)
                        .filter(id -> id != null)
                        .max(Long::compareTo)
                        .orElse(0L) + 1
        );

        lenient().when(creditAccountRepository.findById(account.getId())).thenReturn(Optional.of(account));
        lenient().when(creditInstallmentRepository.findById(any(Long.class))).thenAnswer(invocation -> installments.stream()
                .filter(installment -> invocation.getArgument(0).equals(installment.getId()))
                .findFirst());
        when(creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(account.getId())).thenAnswer(invocation -> installments.stream()
                .sorted(Comparator.comparing(CreditInstallment::getInstallmentNumber)
                        .thenComparing(CreditInstallment::getId, Comparator.nullsLast(Long::compareTo)))
                .toList());
        lenient().when(creditInstallmentRepository.save(any(CreditInstallment.class))).thenAnswer(invocation -> {
            CreditInstallment installment = invocation.getArgument(0);
            if (installment.getId() == null) {
                installment.setId(nextInstallmentId.getAndIncrement());
            }
            boolean alreadyPresent = installments.stream()
                    .anyMatch(existing -> installment.getId().equals(existing.getId()));
            if (!alreadyPresent) {
                installments.add(installment);
            }
            return installment;
        });
        when(creditPaymentRepository.findByAccount_IdOrderByPaidAtAscIdAsc(account.getId())).thenAnswer(invocation -> payments.stream()
                .sorted(Comparator.comparing(CreditPayment::getPaidAt)
                        .thenComparing(CreditPayment::getId, Comparator.nullsLast(Long::compareTo)))
                .toList());
        when(creditPaymentRepository.save(any(CreditPayment.class))).thenAnswer(invocation -> {
            CreditPayment payment = invocation.getArgument(0);
            if (payment.getId() == null) {
                payment.setId(nextPaymentId.getAndIncrement());
            }
            boolean alreadyPresent = payments.stream()
                    .anyMatch(existing -> payment.getId().equals(existing.getId()));
            if (!alreadyPresent) {
                payments.add(payment);
            }
            return payment;
        });
        when(companySettingsService.getSettings()).thenReturn(settings);
    }

    private CreditAccount account(Long id, PaymentFrequency paymentFrequency, String totalAmount) {
        CreditAccount account = new CreditAccount();
        account.setId(id);
        account.setPaymentFrequency(paymentFrequency);
        account.setTotalAmount(new BigDecimal(totalAmount));
        account.setBalance(new BigDecimal(totalAmount));
        account.setStatus(AccountStatus.OPEN);
        com.sales.maidav.model.client.Client client = new com.sales.maidav.model.client.Client();
        client.setId(id + 1000);
        client.setFirstName("Juan");
        client.setLastName("Perez");
        client.setPhone("11 2233-4455");
        account.setClient(client);
        return account;
    }

    private CreditInstallment installment(CreditAccount account, Long id, int number, String amount, LocalDate dueDate) {
        CreditInstallment installment = new CreditInstallment();
        installment.setId(id);
        installment.setAccount(account);
        installment.setInstallmentNumber(number);
        installment.setDueDate(dueDate);
        installment.setAmount(new BigDecimal(amount));
        installment.setPaidAmount(BigDecimal.ZERO.setScale(2));
        installment.setStatus(InstallmentStatus.PENDING);
        return installment;
    }

    private CreditPayment payment(CreditAccount account,
                                  Long id,
                                  String amount,
                                  String impactAmount,
                                  LocalDate paidAt,
                                  PaymentCollectionMethod paymentMethod) {
        CreditPayment payment = new CreditPayment();
        payment.setId(id);
        payment.setAccount(account);
        payment.setAmount(new BigDecimal(amount));
        payment.setImpactAmount(new BigDecimal(impactAmount));
        payment.setPaidAt(paidAt);
        payment.setPaymentMethod(paymentMethod);
        return payment;
    }

    private CreditPayment reversalPayment(CreditAccount account,
                                          Long id,
                                          LocalDate paidAt,
                                          Long targetInstallmentId) {
        CreditPayment payment = payment(account, id, "0.00", "0.00", paidAt, PaymentCollectionMethod.BANK);
        payment.setReversal(true);
        payment.setTargetInstallmentId(targetInstallmentId);
        return payment;
    }

    private com.sales.maidav.model.sale.SaleItem saleItem(Sale sale, String description, int quantity) {
        com.sales.maidav.model.sale.SaleItem saleItem = new com.sales.maidav.model.sale.SaleItem();
        saleItem.setSale(sale);
        saleItem.setQuantity(quantity);
        com.sales.maidav.model.product.Product product = new com.sales.maidav.model.product.Product();
        product.setDescription(description);
        saleItem.setProduct(product);
        return saleItem;
    }

    private void invokeRecalculateAccountState(CreditAccount account) throws Exception {
        Method method = CreditAccountServiceImpl.class.getDeclaredMethod("recalculateAccountState", CreditAccount.class);
        method.setAccessible(true);
        method.invoke(service, account);
    }
}


