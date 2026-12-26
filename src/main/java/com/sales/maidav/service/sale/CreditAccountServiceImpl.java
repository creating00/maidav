package com.sales.maidav.service.sale;

import com.sales.maidav.model.sale.*;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.model.settings.MoraNotificationTiming;
import com.sales.maidav.repository.sale.CreditAccountRepository;
import com.sales.maidav.repository.sale.CreditInstallmentRepository;
import com.sales.maidav.repository.sale.CreditPaymentRepository;
import com.sales.maidav.repository.sale.CreditPaymentAllocationRepository;
import com.sales.maidav.repository.sale.SaleItemRepository;
import com.sales.maidav.repository.user.UserRepository;
import com.sales.maidav.service.settings.CompanySettingsService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Transactional
public class CreditAccountServiceImpl implements CreditAccountService {

    private static final int ALLOCATION_SUMMARY_MAX_LENGTH = 255;
    private static final DateTimeFormatter MORA_DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Pattern ALLOCATION_INSTALLMENT_PATTERN = Pattern.compile("Cuota\\s+#(\\d+)");

    private final CreditAccountRepository creditAccountRepository;
    private final CreditInstallmentRepository creditInstallmentRepository;
    private final CreditPaymentRepository creditPaymentRepository;
    private final CreditPaymentAllocationRepository creditPaymentAllocationRepository;
    private final SaleItemRepository saleItemRepository;
    private final CompanySettingsService companySettingsService;
    private final UserRepository userRepository;
    private final EntityManager entityManager;

    @Override
    public List<CreditAccount> findAll() {
        if (isCurrentUserAdmin()) {
            return creditAccountRepository.findAll().stream()
                    .filter(this::isVisibleAccount)
                    .toList();
        }
        Long sellerId = currentUserId();
        return sellerId == null ? List.of() : creditAccountRepository.findBySale_Seller_Id(sellerId).stream()
                .filter(this::isVisibleAccount)
                .toList();
    }

    @Override
    public CreditAccount findById(Long id) {
        if (isCurrentUserAdmin()) {
            CreditAccount account = creditAccountRepository.findById(id)
                    .orElseThrow(() -> new RuntimeException("Cuenta no encontrada"));
            return requireVisibleAccount(account);
        }
        Long sellerId = currentUserId();
        CreditAccount account = creditAccountRepository.findByIdAndSale_Seller_Id(id, sellerId == null ? -1L : sellerId)
                .orElseThrow(() -> new RuntimeException("Cuenta no encontrada"));
        return requireVisibleAccount(account);
    }

    @Override
    public CreditAccount findBySaleId(Long saleId) {
        if (isCurrentUserAdmin()) {
            CreditAccount account = creditAccountRepository.findBySale_Id(saleId)
                    .orElseThrow(() -> new RuntimeException("Cuenta no encontrada"));
            return requireVisibleAccount(account);
        }
        Long sellerId = currentUserId();
        CreditAccount account = creditAccountRepository.findBySale_IdAndSale_Seller_Id(saleId, sellerId == null ? -1L : sellerId)
                .orElseThrow(() -> new RuntimeException("Cuenta no encontrada"));
        return requireVisibleAccount(account);
    }

    @Override
    public void registerPayment(Long accountId, BigDecimal amount) {
        registerPayment(accountId, amount, null, null, PaymentCollectionMethod.BANK, null);
    }

    @Override
    public void registerPayment(Long accountId, BigDecimal amount, List<Long> installmentIds) {
        registerPayment(accountId, amount, installmentIds, null, PaymentCollectionMethod.BANK, null);
    }

    @Override
    public void registerPayment(Long accountId, BigDecimal amount, List<Long> installmentIds, String registeredBy,
                                PaymentCollectionMethod paymentMethod) {
        registerPayment(accountId, amount, installmentIds, registeredBy, paymentMethod, null);
    }

    @Override
    public CreditPayment registerPayment(Long accountId, BigDecimal amount, List<Long> installmentIds, String registeredBy,
                                         PaymentCollectionMethod paymentMethod, String operationToken) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidSaleException("El pago debe ser mayor a cero");
        }
        CreditAccount account = findById(accountId);
        entityManager.refresh(account, LockModeType.PESSIMISTIC_WRITE);
        if (account.getStatus() == AccountStatus.VOID) {
            throw new InvalidSaleException("La cuenta esta anulada");
        }
        if (account.getStatus() == AccountStatus.CLOSED) {
            throw new InvalidSaleException("La cuenta ya esta saldada");
        }
        String normalizedOperationToken = trimToNull(operationToken);
        if (normalizedOperationToken != null) {
            CreditPayment existingPayment = creditPaymentRepository
                    .findByAccount_IdAndOperationToken(accountId, normalizedOperationToken)
                    .orElse(null);
            if (existingPayment != null) {
                return existingPayment;
            }
        }

        CreditPayment payment = new CreditPayment();
        payment.setAccount(account);
        payment.setAmount(amount.setScale(2, RoundingMode.HALF_UP));
        payment.setPaidAt(LocalDate.now());
        payment.setRegisteredBy(trimToNull(registeredBy));
        payment.setOperationToken(normalizedOperationToken);
        payment.setInstallmentIds(serializeInstallmentIds(installmentIds));
        PaymentCollectionMethod resolvedMethod = paymentMethod == null ? PaymentCollectionMethod.BANK : paymentMethod;
        payment.setPaymentMethod(resolvedMethod);

        List<CreditInstallment> installments = resolveInstallments(accountId, installmentIds);
        List<PaymentAllocation> priorAllocations = collectCurrentAllocations(account);
        int priorAllocationCount = priorAllocations.size();
        PaymentApplicationResult applicationResult = applyPaymentToInstallments(
                account,
                installments,
                amount.setScale(2, RoundingMode.HALF_UP),
                resolvedMethod,
                LocalDate.now(),
                payment.getId(),
                selectedInstallmentIds(installmentIds),
                priorAllocations
        );
        List<PaymentAllocation> newAllocations = new ArrayList<>(applicationResult.allocations()
                .subList(priorAllocationCount, applicationResult.allocations().size()));
        BigDecimal impactAmount = applicationResult.impactAmount();

        boolean hasCollectedAmount = newAllocations.stream()
                .anyMatch(allocation -> allocation.collectedAmount() != null
                        && allocation.collectedAmount().compareTo(BigDecimal.ZERO) > 0);
        if (!hasCollectedAmount) {
            throw new InvalidSaleException("El pago no pudo aplicarse a cuotas pendientes");
        }
        BigDecimal newBalance = account.getBalance().subtract(impactAmount);
        if (newBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidSaleException("El pago supera el saldo");
        }

        payment.setImpactAmount(impactAmount.setScale(2, RoundingMode.HALF_UP));
        payment.setAllocationSummary(buildAllocationSummary(applicationResult.paymentReferences()));
        try {
            creditPaymentRepository.save(payment);
        } catch (DataIntegrityViolationException ex) {
            if (normalizedOperationToken != null) {
                return creditPaymentRepository.findByAccount_IdAndOperationToken(accountId, normalizedOperationToken)
                        .orElseThrow(() -> ex);
            }
            throw ex;
        }
        persistAllocations(account, newAllocations,
                Map.of(), installments, payment, Map.of(), Map.of(), true);
        account.setBalance(newBalance.setScale(2, RoundingMode.HALF_UP));
        if (account.getBalance().compareTo(BigDecimal.ZERO) == 0) {
            account.setStatus(AccountStatus.CLOSED);
        } else {
            account.setStatus(AccountStatus.OPEN);
        }
        return payment;
    }

    @Override
    public void updatePayment(Long accountId, Long paymentId, BigDecimal amount, LocalDate paidAt,
                              PaymentCollectionMethod paymentMethod) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidSaleException("El pago debe ser mayor a cero");
        }
        if (paidAt == null) {
            throw new InvalidSaleException("La fecha de pago es obligatoria");
        }

        CreditAccount account = findById(accountId);
        CreditPayment payment = creditPaymentRepository.findById(paymentId)
                .orElseThrow(() -> new InvalidSaleException("Pago no encontrado"));
        if (!payment.getAccount().getId().equals(accountId)) {
            throw new InvalidSaleException("El pago no pertenece a la cuenta");
        }
        if (payment.isReversal()) {
            throw new InvalidSaleException("Las reversiones de anulacion no pueden editarse manualmente");
        }

        payment.setAmount(amount.setScale(2, RoundingMode.HALF_UP));
        payment.setPaidAt(paidAt);
        payment.setPaymentMethod(paymentMethod == null ? PaymentCollectionMethod.BANK : paymentMethod);

        recalculateAccountState(account);
    }

    @Override
    public void voidInstallment(Long accountId, Long installmentId, String voidedBy, String reason) {
        if (!isCurrentUserAdmin()) {
            throw new InvalidSaleException("Solo el administrador puede anular cuotas");
        }
        CreditInstallment installment = creditInstallmentRepository.findById(installmentId)
                .orElseThrow(() -> new InvalidSaleException("Cuota no encontrada"));
        if (!installment.getAccount().getId().equals(accountId)) {
            throw new InvalidSaleException("La cuota no pertenece a la cuenta");
        }
        if (installment.isVoided() || installment.getStatus() == InstallmentStatus.VOID) {
            throw new InvalidSaleException("La cuota ya fue anulada");
        }

        List<PaymentAllocation> currentAllocations = collectCurrentAllocations(installment.getAccount());
        List<PaymentAllocation> installmentAllocations = currentAllocations.stream()
                .filter(allocation -> installmentId.equals(allocation.installmentId()))
                .toList();
        if (!hasCurrentPaymentImpact(installmentAllocations)) {
            throw new InvalidSaleException("Solo se pueden anular cuotas con pagos aplicados");
        }
        List<PaymentAllocation> impactedAllocations = resolveImpactedAllocationsForVoid(installmentAllocations);

        // FIX ANULACION CUOTA
        // AUDITORIA ANULACION
        installment.setVoided(true);
        installment.setStatus(InstallmentStatus.VOID);
        installment.setVoidedAt(LocalDateTime.now());
        installment.setVoidedBy(trimToNull(voidedBy));
        installment.setVoidReason(trimToNull(reason));
        creditInstallmentRepository.save(installment);

        // RESTAURAR CUOTA REIMPACTABLE
        CreditInstallment restoredInstallment = restoreInstallmentForReimpact(installment);
        creditInstallmentRepository.save(restoredInstallment);

        // REVERSION IMPACTO ECONOMICO
        buildReversalPayments(installment, restoredInstallment, impactedAllocations, voidedBy, reason)
                .forEach(creditPaymentRepository::save);

        // RECALCULO DE TOTALES
        recalculateAccountState(installment.getAccount());
    }

    @Override
    public Map<Long, BigDecimal> getAppliedCarryForwardAmounts(Long accountId) {
        CreditAccount account = findById(accountId);
        Map<Long, BigDecimal> carryForwardAmounts = new HashMap<>();
        for (PaymentAllocation allocation : collectCurrentAllocations(account)) {
            if (!allocation.carriedForward()
                    || allocation.installmentId() == null
                    || allocation.collectedAmount() == null
                    || allocation.collectedAmount().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            carryForwardAmounts.merge(
                    allocation.installmentId(),
                    allocation.collectedAmount().setScale(2, RoundingMode.HALF_UP),
                    BigDecimal::add
            );
        }
        carryForwardAmounts.replaceAll((installmentId, amount) -> amount.setScale(2, RoundingMode.HALF_UP));
        return carryForwardAmounts;
    }

    @Override
    public Map<Long, BigDecimal> getAppliedCashAmounts(Long accountId) {
        CreditAccount account = findById(accountId);
        Map<Long, LocalDate> dueDatesByInstallment = new HashMap<>();
        for (CreditInstallment installment : creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(accountId)) {
            dueDatesByInstallment.put(installment.getId(), installment.getDueDate());
        }
        Map<Long, BigDecimal> cashAmounts = new HashMap<>();
        for (PaymentAllocation allocation : collectCurrentAllocations(account)) {
            LocalDate dueDate = allocation.installmentId() == null ? null : dueDatesByInstallment.get(allocation.installmentId());
            if (allocation.installmentId() == null
                    || allocation.collectedAmount() == null
                    || allocation.collectedAmount().compareTo(BigDecimal.ZERO) <= 0
                    || allocation.paidAt() == null
                    || dueDate == null
                    || allocation.paidAt().isAfter(dueDate)) {
                continue;
            }
            cashAmounts.merge(allocation.installmentId(), allocation.collectedAmount(), BigDecimal::add);
        }
        cashAmounts.replaceAll((installmentId, amount) -> amount.setScale(2, RoundingMode.HALF_UP));
        return cashAmounts;
    }

    @Override
    public MoraWarningInfo getMoraWarning(Long accountId) {
        CreditAccount account = findById(accountId);
        CompanySettings settings = companySettingsService.getSettings();
        if (!isMoraWarningConfigured(settings)) {
            return MoraWarningInfo.notConfigured("Configura el aviso de mora en Configuracion para habilitar este boton");
        }

        LocalDate today = LocalDate.now();
        List<CreditInstallment> pendingInstallments = creditInstallmentRepository
                .findByAccount_IdOrderByInstallmentNumber(accountId)
                .stream()
                .filter(this::isPendingInstallment)
                .filter(installment -> installment.getDueDate() != null)
                .sorted(Comparator.comparing(CreditInstallment::getDueDate)
                        .thenComparing(CreditInstallment::getInstallmentNumber, Comparator.nullsLast(Integer::compareTo)))
                .toList();

        if (pendingInstallments.isEmpty()) {
            return MoraWarningInfo.empty(true, "No hay cuotas pendientes dentro de esta cuenta");
        }

        CreditInstallment overdueInstallment = pendingInstallments.stream()
                .filter(installment -> isDueOrOverdue(installment, today))
                .findFirst()
                .orElse(null);

        CreditInstallment highlightedInstallment = overdueInstallment != null
                ? overdueInstallment
                : pendingInstallments.stream()
                .filter(installment -> isWithinMoraWarningRange(installment, today, settings))
                .findFirst()
                .orElse(null);

        CreditInstallment messageInstallment = highlightedInstallment != null
                ? highlightedInstallment
                : pendingInstallments.get(0);
        BigDecimal pendingAmount = remainingAmount(messageInstallment.getAmount(), messageInstallment.getPaidAmount());
        long daysOverdue = Math.max(0, ChronoUnit.DAYS.between(messageInstallment.getDueDate(), today));
        long daysUntilDue = Math.max(0, ChronoUnit.DAYS.between(today, messageInstallment.getDueDate()));
        String tooltip = highlightedInstallment != null
                ? "Cliente dentro del rango de aviso de mora"
                : "Cliente fuera del rango de aviso de mora";
        String whatsappPhone = normalizeWhatsappPhone(account);
        String whatsappUrl = buildWhatsappUrl(whatsappPhone, buildMoraMessage(account, messageInstallment, today, settings));
        WarningPresentation warningPresentation = resolveWarningPresentation(
                highlightedInstallment != null,
                isDueOrOverdue(messageInstallment, today)
        );

        return new MoraWarningInfo(
                true,
                true,
                highlightedInstallment != null,
                buildMoraMessage(account, messageInstallment, today, settings),
                tooltip,
                messageInstallment.getId(),
                messageInstallment.getInstallmentNumber(),
                messageInstallment.getDueDate(),
                daysOverdue,
                daysUntilDue,
                pendingAmount,
                warningPresentation.actionLabel(),
                warningPresentation.priority(),
                warningPresentation.priorityLabel(),
                whatsappUrl,
                whatsappPhone,
                whatsappUrl != null
        );
    }

    private List<CreditInstallment> resolveInstallments(Long accountId, List<Long> installmentIds) {
        List<CreditInstallment> activeInstallments = creditInstallmentRepository
                .findByAccount_IdOrderByInstallmentNumber(accountId)
                .stream()
                .filter(installment -> !installment.isVoided() && installment.getStatus() != InstallmentStatus.VOID)
                .toList();
        if (installmentIds == null || installmentIds.isEmpty()) {
            return activeInstallments;
        }
        int firstSelectedIndex = -1;
        for (int index = 0; index < activeInstallments.size(); index++) {
            if (installmentIds.contains(activeInstallments.get(index).getId())) {
                firstSelectedIndex = index;
                break;
            }
        }
        if (firstSelectedIndex < 0) {
            return List.of();
        }
        return activeInstallments.subList(firstSelectedIndex, activeInstallments.size());
    }

    private PaymentApplicationResult applyPaymentToInstallments(CreditAccount account,
                                                                List<CreditInstallment> installments,
                                                                BigDecimal inputAmount,
                                                                PaymentCollectionMethod paymentMethod,
                                                                LocalDate paidAt,
                                                                Long paymentId,
                                                                Set<Long> selectedInstallmentIds,
                                                                List<PaymentAllocation> allocations) {
        BigDecimal remainingInput = inputAmount == null ? BigDecimal.ZERO : inputAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal impactAmount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal cashRecargo = resolveCashRecargo();
        Map<Integer, String> paymentReferences = new LinkedHashMap<>();
        boolean carryForwardAvailable = false;

        for (int index = 0; index < installments.size(); index++) {
            CreditInstallment installment = installments.get(index);
            if (remainingInput.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            if (installment.getStatus() == InstallmentStatus.PAID || installment.getStatus() == InstallmentStatus.VOID || installment.isVoided()) {
                continue;
            }

            BigDecimal paidAmount = installment.getPaidAmount() == null
                    ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                    : installment.getPaidAmount().setScale(2, RoundingMode.HALF_UP);
            BigDecimal financedRemaining = installment.getAmount().subtract(paidAmount).setScale(2, RoundingMode.HALF_UP);
            if (financedRemaining.compareTo(BigDecimal.ZERO) <= 0) {
                installment.setStatus(InstallmentStatus.PAID);
                continue;
            }
            // SALDO A FAVOR
            // APLICAR SALDO A FAVOR A PROXIMA CUOTA
            boolean manualCashPricing = usesCashPricing(account, installment, paymentMethod, paidAt);
            boolean carriedForward = carryForwardAvailable
                    && !(manualCashPricing && installment.getCashAmount() != null
                         && installment.getCashAmount().compareTo(BigDecimal.ZERO) > 0)
                    && !isExplicitlySelectedInstallment(installment, selectedInstallmentIds);
            BigDecimal collectedNeeded = carriedForward
                    ? financedRemaining
                    : resolveCollectedAmountDue(account, installment, financedRemaining, cashRecargo, paymentMethod, paidAt, allocations);
            BigDecimal collectedApplied = remainingInput.min(collectedNeeded).setScale(2, RoundingMode.HALF_UP);
            BigDecimal allocationImpact = carriedForward
                    ? collectedApplied
                    : resolveImpactAmount(account, installment, financedRemaining, collectedApplied, collectedNeeded, cashRecargo, paymentMethod, paidAt);
            if (allocationImpact.compareTo(BigDecimal.ZERO) <= 0 && collectedApplied.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            BigDecimal newPaidAmount = paidAmount.add(allocationImpact).setScale(2, RoundingMode.HALF_UP);
            installment.setPaidAmount(newPaidAmount);
            installment.setStatus(newPaidAmount.compareTo(BigDecimal.ZERO) <= 0
                    ? InstallmentStatus.PENDING
                    : newPaidAmount.compareTo(installment.getAmount().setScale(2, RoundingMode.HALF_UP)) >= 0
                    ? InstallmentStatus.PAID
                    : InstallmentStatus.PARTIAL);
            installment.setPaidAt(paidAt);
            BigDecimal remainingAfterAllocation = installment.getAmount()
                    .subtract(newPaidAmount)
                    .max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            remainingInput = remainingInput.subtract(collectedApplied).setScale(2, RoundingMode.HALF_UP);
            impactAmount = impactAmount.add(allocationImpact).setScale(2, RoundingMode.HALF_UP);
            paymentReferences.put(
                    installment.getInstallmentNumber(),
                    buildPaymentReference(
                            account,
                        installment,
                        paymentMethod,
                        paidAt,
                        collectedApplied,
                        manualCashPricing
                                ? collectedNeeded.subtract(collectedApplied).max(BigDecimal.ZERO)
                                : remainingAfterAllocation,
                        carriedForward,
                        installment.getStatus() == InstallmentStatus.PAID
                )
            );
            allocations.add(new PaymentAllocation(
                    paymentId,
                    paidAt,
                    installment.getId(),
                    installment.getInstallmentNumber(),
                    paymentMethod,
                    carriedForward,
                    collectedApplied,
                    allocationImpact
            ));
            carryForwardAvailable = remainingInput.compareTo(BigDecimal.ZERO) > 0;
        }

        return new PaymentApplicationResult(
                impactAmount.setScale(2, RoundingMode.HALF_UP),
                paymentReferences,
                allocations
        );
    }

    private BigDecimal resolveCollectedAmountDue(CreditAccount account,
                                                 CreditInstallment installment,
                                                 BigDecimal financedRemaining,
                                                 BigDecimal cashRecargo,
                                                 PaymentCollectionMethod paymentMethod,
                                                 LocalDate paidAt,
                                                 List<PaymentAllocation> allocations) {
        if (usesCashPricing(account, installment, paymentMethod, paidAt)) {
            BigDecimal alreadyCollected = allocations.stream()
                    .filter(allocation -> installment.getId().equals(allocation.installmentId()))
                    .map(PaymentAllocation::collectedAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return resolveFullCashAmount(account, installment, cashRecargo).subtract(alreadyCollected).max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
        }
        return CreditPaymentPricingSupport.resolveCollectedAmountDue(
                financedRemaining,
                cashRecargo,
                paymentMethod,
                account.getPaymentFrequency(),
                installment.getDueDate(),
                paidAt
        );
    }

    private BigDecimal resolveImpactAmount(CreditAccount account,
                                           CreditInstallment installment,
                                           BigDecimal financedRemaining,
                                           BigDecimal collectedAmount,
                                           BigDecimal collectedNeeded,
                                           BigDecimal cashRecargo,
                                           PaymentCollectionMethod paymentMethod,
                                           LocalDate paidAt) {
        if (!usesCashPricing(account, installment, paymentMethod, paidAt)) {
            return CreditPaymentPricingSupport.resolveImpactAmount(
                    financedRemaining,
                    collectedAmount,
                    cashRecargo,
                    paymentMethod,
                    account.getPaymentFrequency(),
                    installment.getDueDate(),
                    paidAt
            );
        }
        if (collectedNeeded.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        if (collectedAmount.compareTo(collectedNeeded) >= 0) {
            return financedRemaining.setScale(2, RoundingMode.HALF_UP);
        }
        return collectedAmount.min(financedRemaining).setScale(2, RoundingMode.HALF_UP);
    }

    private boolean usesCashPricing(CreditAccount account,
                                    CreditInstallment installment,
                                    PaymentCollectionMethod paymentMethod,
                                    LocalDate paidAt) {
        return CreditPaymentPricingSupport.usesCashValue(
                paymentMethod,
                account.getPaymentFrequency(),
                installment.getDueDate(),
                paidAt
        );
    }

    private BigDecimal resolveFullCashAmount(CreditAccount account,
                                             CreditInstallment installment,
                                             BigDecimal cashRecargo) {
        if (installment.getCashAmount() != null && installment.getCashAmount().compareTo(BigDecimal.ZERO) > 0) {
            return installment.getCashAmount().setScale(2, RoundingMode.HALF_UP);
        }
        return CreditPaymentPricingSupport.resolveInstallmentCashValue(
                installment.getAmount(),
                cashRecargo,
                account.getPaymentFrequency()
        );
    }

    private BigDecimal resolveCashRecargo() {
        BigDecimal recargo = companySettingsService.getSettings().getCalcRecargo();
        if (recargo == null || recargo.compareTo(BigDecimal.ZERO) <= 0) {
            return new BigDecimal("1.26");
        }
        return recargo;
    }

    private boolean isWithinMoraWarningRange(CreditInstallment installment,
                                             LocalDate today,
                                             CompanySettings settings) {
        if (installment == null || installment.getDueDate() == null || today == null || !isMoraWarningConfigured(settings)) {
            return false;
        }
        return isWithinMoraWarningRange(
                installment.getDueDate(),
                today,
                settings.getMoraNoticeDays(),
                settings.getMoraNoticeTiming()
        );
    }

    private boolean isWithinMoraWarningRange(LocalDate dueDate,
                                             LocalDate today,
                                             Integer configuredDays,
                                             MoraNotificationTiming timing) {
        if (dueDate == null || today == null || configuredDays == null || timing == null || configuredDays < 0) {
            return false;
        }
        LocalDate start = timing == MoraNotificationTiming.BEFORE_DUE_DATE
                ? dueDate.minusDays(configuredDays)
                : dueDate;
        LocalDate end = timing == MoraNotificationTiming.BEFORE_DUE_DATE
                ? dueDate
                : dueDate.plusDays(configuredDays);
        return !today.isBefore(start) && !today.isAfter(end);
    }

    private String buildMoraMessage(CreditAccount account,
                                    CreditInstallment installment,
                                    LocalDate today,
                                    CompanySettings settings) {
        if (account == null || installment == null || !isMoraWarningConfigured(settings)) {
            return "";
        }
        BigDecimal pendingAmount = remainingAmount(installment.getAmount(), installment.getPaidAmount());
        long daysOverdue = Math.max(0, ChronoUnit.DAYS.between(installment.getDueDate(), today));
        long daysUntilDue = Math.max(0, ChronoUnit.DAYS.between(today, installment.getDueDate()));

        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("{CLIENTE}", buildClientFullName(account));
        placeholders.put("{CUOTA}", "#" + installment.getInstallmentNumber());
        placeholders.put("{FECHA_VENCIMIENTO}", formatDate(installment.getDueDate()));
        placeholders.put("{DIAS_MORA}", String.valueOf(daysOverdue));
        placeholders.put("{DIAS_PARA_VENCIMIENTO}", String.valueOf(daysUntilDue));
        placeholders.put("{IMPORTE}", formatMoney(pendingAmount));
        placeholders.put("{NUMERO_CREDITO}", account.getAccountNumber() != null ? account.getAccountNumber() : String.valueOf(account.getId()));
        placeholders.put("{SALDO_CUENTA}", formatMoney(account.getBalance()));
        placeholders.put("{PRODUCTOS}", buildProductsDescription(account));

        String message = settings.getMoraNoticeTemplate();
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            message = message.replace(entry.getKey(), entry.getValue());
        }
        return message;
    }

    private String buildProductsDescription(CreditAccount account) {
        if (account == null || account.getSale() == null || account.getSale().getId() == null) {
            return "Sin productos";
        }
        List<String> productDescriptions = saleItemRepository.findBySale_IdOrderByIdAsc(account.getSale().getId()).stream()
                .map(saleItem -> {
                    String description = saleItem.getProduct() != null ? saleItem.getProduct().getDescription() : null;
                    Integer quantity = saleItem.getQuantity();
                    if (description == null || description.isBlank()) {
                        return null;
                    }
                    return quantity != null && quantity > 1
                            ? quantity + " x " + description.trim()
                            : description.trim();
                })
                .filter(description -> description != null && !description.isBlank())
                .distinct()
                .toList();
        return productDescriptions.isEmpty() ? "Sin productos" : String.join(", ", productDescriptions);
    }

    private boolean isMoraWarningConfigured(CompanySettings settings) {
        return settings != null
                && settings.getMoraNoticeTemplate() != null
                && !settings.getMoraNoticeTemplate().isBlank()
                && settings.getMoraNoticeDays() != null
                && settings.getMoraNoticeDays() >= 0
                && settings.getMoraNoticeTiming() != null;
    }

    private boolean isPendingInstallment(CreditInstallment installment) {
        return installment != null
                && !installment.isVoided()
                && installment.getStatus() != InstallmentStatus.VOID
                && (installment.getStatus() == InstallmentStatus.PENDING
                || installment.getStatus() == InstallmentStatus.PARTIAL);
    }

    private BigDecimal remainingAmount(BigDecimal amount, BigDecimal paidAmount) {
        if (amount == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal paid = paidAmount == null ? BigDecimal.ZERO : paidAmount;
        BigDecimal remaining = amount.subtract(paid);
        return remaining.compareTo(BigDecimal.ZERO) < 0
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : remaining.setScale(2, RoundingMode.HALF_UP);
    }

    private String buildClientFullName(CreditAccount account) {
        if (account == null || account.getClient() == null) {
            return "-";
        }
        String firstName = account.getClient().getFirstName() == null ? "" : account.getClient().getFirstName().trim();
        String lastName = account.getClient().getLastName() == null ? "" : account.getClient().getLastName().trim();
        String fullName = (firstName + " " + lastName).trim();
        return fullName.isEmpty() ? "-" : fullName;
    }

    private String formatDate(LocalDate date) {
        return date == null ? "-" : MORA_DATE_FORMATTER.format(date);
    }

    private WarningPresentation resolveWarningPresentation(boolean highlighted, boolean dueOrOverdue) {
        if (highlighted && dueOrOverdue) {
            return new WarningPresentation("AVISAR MORA", 3, "Mora");
        }
        if (highlighted) {
            return new WarningPresentation("AVISAR VENCIMIENTO", 2, "Vencimiento");
        }
        return new WarningPresentation("CUOTA AL DIA", 1, "Al dia");
    }

    private boolean isDueOrOverdue(CreditInstallment installment, LocalDate today) {
        return installment != null
                && installment.getDueDate() != null
                && today != null
                && !today.isBefore(installment.getDueDate());
    }

    private String normalizeWhatsappPhone(CreditAccount account) {
        if (account == null || account.getClient() == null || account.getClient().getPhone() == null) {
            return null;
        }
        String digits = account.getClient().getPhone().replaceAll("\\D", "");
        if (digits.isBlank()) {
            return null;
        }
        if (digits.startsWith("549")) {
            return digits;
        }
        if (digits.startsWith("54")) {
            return digits;
        }
        if (digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        return "54" + digits;
    }

    private String buildWhatsappUrl(String whatsappPhone, String message) {
        if (whatsappPhone == null || whatsappPhone.isBlank() || message == null || message.isBlank()) {
            return null;
        }
        return "https://wa.me/" + whatsappPhone + "?text=" + URLEncoder.encode(message, StandardCharsets.UTF_8);
    }

    private void recalculateAccountState(CreditAccount account) {
        List<CreditInstallment> installments = creditInstallmentRepository
                .findByAccount_IdOrderByInstallmentNumber(account.getId());
        Map<Long, BigDecimal> previousPaidByInstallment = new HashMap<>();
        for (CreditInstallment installment : installments) {
            previousPaidByInstallment.put(installment.getId(),
                    installment.getPaidAmount() == null ? BigDecimal.ZERO : installment.getPaidAmount());
        }
        List<CreditPayment> payments = creditPaymentRepository
                .findByAccount_IdOrderByPaidAtAscIdAsc(account.getId());
        ReplayResult replayResult = replayAccountState(account, installments, payments, true);
        Map<Long, CreditInstallment> replayInstallmentsById = replayResult.installmentsById();

        for (CreditInstallment installment : installments) {
            if (installment.isVoided() || installment.getStatus() == InstallmentStatus.VOID) {
                installment.setVoided(true);
                installment.setStatus(InstallmentStatus.VOID);
                continue;
            }
            CreditInstallment replayInstallment = replayInstallmentsById.get(installment.getId());
            if (replayInstallment == null) {
                installment.setPaidAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
                installment.setStatus(InstallmentStatus.PENDING);
                installment.setPaidAt(null);
                continue;
            }
            installment.setPaidAmount(replayInstallment.getPaidAmount());
            installment.setStatus(replayInstallment.getStatus());
            installment.setPaidAt(replayInstallment.getPaidAt());
        }

        List<CreditInstallment> activeInstallments = installments.stream()
                .filter(this::isActiveInstallment)
                .toList();

        BigDecimal recalculatedTotal = activeInstallments.stream()
                .map(CreditInstallment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalPaid = payments.stream()
                .map(CreditPayment::getImpactAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal newBalance = recalculatedTotal.subtract(totalPaid).setScale(2, RoundingMode.HALF_UP);
        if (newBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidSaleException("No se puede anular la cuota porque los pagos ya superan el saldo recalculado");
        }
        account.setTotalAmount(recalculatedTotal);
        account.setBalance(newBalance);
        account.setStatus(newBalance.compareTo(BigDecimal.ZERO) == 0 ? AccountStatus.CLOSED : AccountStatus.OPEN);
        List<CreditPaymentAllocation> previousAllocations =
                creditPaymentAllocationRepository.findByAccount_Id(account.getId());
        Map<Long, Boolean> verifiedPayments = new HashMap<>();
        Map<Long, BigDecimal> previousImpactByInstallment = new HashMap<>();
        Map<Long, Map<Long, CreditPaymentAllocation>> previousByPaymentAndInstallment = new HashMap<>();
        for (CreditPaymentAllocation allocation : previousAllocations) {
            verifiedPayments.merge(allocation.getPayment().getId(), allocation.isVerified(), Boolean::logicalAnd);
            previousImpactByInstallment.merge(allocation.getInstallment().getId(),
                    allocation.getImpactAmount(), BigDecimal::add);
            previousByPaymentAndInstallment
                    .computeIfAbsent(allocation.getPayment().getId(), ignored -> new HashMap<>())
                    .put(allocation.getInstallment().getId(), allocation);
        }
        boolean previouslyComplete = previousAllocations.stream().allMatch(CreditPaymentAllocation::isVerified)
                && installments.stream().allMatch(installment ->
                previousImpactByInstallment.getOrDefault(installment.getId(), BigDecimal.ZERO)
                        .compareTo(previousPaidByInstallment.getOrDefault(installment.getId(), BigDecimal.ZERO)) == 0);
        creditPaymentAllocationRepository.deleteByAccount_Id(account.getId());
        creditPaymentAllocationRepository.flush();
        Map<Long, CreditPayment> paymentsById = new HashMap<>();
        for (CreditPayment payment : payments) {
            paymentsById.put(payment.getId(), payment);
        }
        persistAllocations(account, replayResult.allocations(), paymentsById, installments, null,
                verifiedPayments, previousByPaymentAndInstallment, previouslyComplete);
    }

    private void persistAllocations(CreditAccount account,
                                    List<PaymentAllocation> allocations,
                                    Map<Long, CreditPayment> paymentsById,
                                    List<CreditInstallment> installments,
                                    CreditPayment newPayment,
                                    Map<Long, Boolean> verifiedPayments,
                                    Map<Long, Map<Long, CreditPaymentAllocation>> previousAllocations,
                                    boolean previouslyComplete) {
        Map<Long, CreditInstallment> installmentsById = new HashMap<>();
        for (CreditInstallment installment : installments) {
            installmentsById.put(installment.getId(), installment);
        }
        List<CreditPaymentAllocation> records = new ArrayList<>();
        for (PaymentAllocation allocation : allocations) {
            if (allocation.installmentId() == null
                    || (allocation.collectedAmount().signum() <= 0 && allocation.impactAmount().signum() <= 0)) {
                continue;
            }
            CreditPayment payment = newPayment != null ? newPayment : paymentsById.get(allocation.paymentId());
            CreditInstallment installment = installmentsById.get(allocation.installmentId());
            if (payment == null || installment == null) {
                throw new InvalidSaleException("No se pudo persistir la asignacion del pago a la cuota");
            }
            CreditPaymentAllocation record = new CreditPaymentAllocation();
            record.setAccount(account);
            record.setPayment(payment);
            record.setInstallment(installment);
            record.setCollectedAmount(allocation.collectedAmount());
            record.setImpactAmount(allocation.impactAmount());
            CreditPaymentAllocation previous = newPayment == null ? previousAllocations
                    .getOrDefault(payment.getId(), Map.of()).get(installment.getId()) : null;
            boolean unchangedVerified = previous != null && previous.isVerified()
                    && previous.getCollectedAmount().compareTo(allocation.collectedAmount()) == 0
                    && previous.getImpactAmount().compareTo(allocation.impactAmount()) == 0;
            record.setVerified(newPayment != null || unchangedVerified
                    || (previouslyComplete && Boolean.TRUE.equals(verifiedPayments.get(payment.getId()))));
            records.add(record);
        }
        creditPaymentAllocationRepository.saveAll(records);
    }

    private CreditInstallment restoreInstallmentForReimpact(CreditInstallment originalInstallment) {
        CreditInstallment restoredInstallment = new CreditInstallment();
        restoredInstallment.setAccount(originalInstallment.getAccount());
        restoredInstallment.setInstallmentNumber(originalInstallment.getInstallmentNumber());
        restoredInstallment.setDueDate(originalInstallment.getDueDate());
        restoredInstallment.setAmount(originalInstallment.getAmount().setScale(2, RoundingMode.HALF_UP));
        restoredInstallment.setCashAmount(originalInstallment.getCashAmount());
        restoredInstallment.setPaidAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        restoredInstallment.setStatus(InstallmentStatus.PENDING);
        restoredInstallment.setPaidAt(null);
        restoredInstallment.setRestoredFromInstallmentId(originalInstallment.getId());
        return restoredInstallment;
    }

    private List<PaymentAllocation> collectCurrentAllocations(CreditAccount account) {
        List<CreditInstallment> accountInstallments = creditInstallmentRepository
                .findByAccount_IdOrderByInstallmentNumber(account.getId());
        List<CreditPayment> payments = creditPaymentRepository.findByAccount_IdOrderByPaidAtAscIdAsc(account.getId());
        return replayAccountState(account, accountInstallments, payments, false).allocations();
    }

    private ReplayResult replayAccountState(CreditAccount account,
                                            List<CreditInstallment> sourceInstallments,
                                            List<CreditPayment> payments,
                                            boolean updatePayments) {
        List<CreditInstallment> replayInstallments = sourceInstallments.stream()
                .map(this::copyInstallmentForReplay)
                .sorted(Comparator.comparing(CreditInstallment::getInstallmentNumber)
                        .thenComparing(CreditInstallment::getId, Comparator.nullsLast(Long::compareTo)))
                .toList();
        Map<Long, CreditInstallment> replayInstallmentsById = new HashMap<>();
        Set<Long> disabledInstallmentIds = new HashSet<>();
        for (CreditInstallment installment : replayInstallments) {
            replayInstallmentsById.put(installment.getId(), installment);
            installment.setVoided(false);
            installment.setStatus(InstallmentStatus.PENDING);
            installment.setPaidAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
            installment.setPaidAt(null);
            if (installment.getRestoredFromInstallmentId() != null) {
                disabledInstallmentIds.add(installment.getId());
            }
        }

        List<PaymentAllocation> allocations = new ArrayList<>();
        for (CreditPayment payment : payments) {
            if (payment.isReversal()) {
                CreditInstallment reversalTarget = applyReversalToInstallments(
                        replayInstallments,
                        replayInstallments,
                        payment
                );
                applyReversalToAllocations(allocations, payment, reversalTarget);
                updateReplayAvailability(disabledInstallmentIds, replayInstallmentsById, reversalTarget);
                if (updatePayments && (payment.getAllocationSummary() == null || payment.getAllocationSummary().isBlank())) {
                    payment.setAllocationSummary("Reversion de anulacion");
                }
                continue;
            }
            PaymentApplicationResult result = applyPaymentToInstallments(
                    account,
                    resolveReplayPaymentInstallments(
                            replayEligibleInstallments(replayInstallments, disabledInstallmentIds),
                            payment
                    ),
                    payment.getAmount(),
                    payment.getPaymentMethod() == null ? PaymentCollectionMethod.BANK : payment.getPaymentMethod(),
                    payment.getPaidAt(),
                    payment.getId(),
                    selectedInstallmentIds(parseInstallmentIds(payment.getInstallmentIds())),
                    allocations
            );
            if (updatePayments) {
                payment.setImpactAmount(result.impactAmount().setScale(2, RoundingMode.HALF_UP));
                payment.setAllocationSummary(buildAllocationSummary(result.paymentReferences()));
            }
        }
        return new ReplayResult(replayInstallmentsById, allocations);
    }

    private List<CreditPayment> buildReversalPayments(CreditInstallment originalInstallment,
                                                      CreditInstallment restoredInstallment,
                                                      List<PaymentAllocation> impactedAllocations,
                                                      String voidedBy,
                                                      String reason) {
        List<CreditPayment> reversalPayments = new ArrayList<>();
        for (PaymentAllocation allocation : impactedAllocations) {
            if (allocation.impactAmount().compareTo(BigDecimal.ZERO) <= 0
                    && allocation.collectedAmount().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            boolean selectedInstallmentAllocation = originalInstallment.getId().equals(allocation.installmentId());
            CreditPayment reversalPayment = new CreditPayment();
            reversalPayment.setAccount(originalInstallment.getAccount());
            reversalPayment.setAmount(allocation.collectedAmount().negate().setScale(2, RoundingMode.HALF_UP));
            reversalPayment.setImpactAmount(allocation.impactAmount().negate().setScale(2, RoundingMode.HALF_UP));
            reversalPayment.setPaidAt(LocalDate.now());
            reversalPayment.setRegisteredBy(trimToNull(voidedBy));
            reversalPayment.setPaymentMethod(allocation.paymentMethod());
            reversalPayment.setReversal(true);
            reversalPayment.setReversalOfPaymentId(allocation.paymentId());
            reversalPayment.setTargetInstallmentId(
                    selectedInstallmentAllocation ? restoredInstallment.getId() : allocation.installmentId()
            );
            reversalPayment.setReversalReason(trimToNull(reason));
            if (selectedInstallmentAllocation) {
                reversalPayment.setAllocationSummary(
                        "Anulacion cuota #" + originalInstallment.getInstallmentNumber()
                                + " -> restaura cuota reimpactable #"
                                + restoredInstallment.getInstallmentNumber()
                );
            } else {
                reversalPayment.setAllocationSummary(
                        "Anulacion cuota #" + originalInstallment.getInstallmentNumber()
                                + " -> revierte saldo aplicado en cuota #"
                                + allocation.installmentNumber()
                );
            }
            reversalPayments.add(reversalPayment);
        }
        return reversalPayments;
    }

    private CreditInstallment applyReversalToInstallments(List<CreditInstallment> activeInstallments,
                                                          List<CreditInstallment> allInstallments,
                                                          CreditPayment payment) {
        Long targetInstallmentId = payment.getTargetInstallmentId();
        if (targetInstallmentId == null) {
            throw new InvalidSaleException("La reversa no tiene cuota de destino");
        }
        CreditInstallment targetInstallment = resolveReversalTargetInstallment(
                activeInstallments,
                allInstallments,
                targetInstallmentId
        );

        BigDecimal currentPaid = targetInstallment.getPaidAmount() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : targetInstallment.getPaidAmount().setScale(2, RoundingMode.HALF_UP);
        BigDecimal reversalImpact = payment.getImpactAmount() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : payment.getImpactAmount().abs().setScale(2, RoundingMode.HALF_UP);
        BigDecimal recalculatedPaid = currentPaid.subtract(reversalImpact).setScale(2, RoundingMode.HALF_UP);
        if (recalculatedPaid.compareTo(BigDecimal.ZERO) < 0) {
            recalculatedPaid = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }

        targetInstallment.setPaidAmount(recalculatedPaid);
        if (recalculatedPaid.compareTo(BigDecimal.ZERO) == 0) {
            targetInstallment.setStatus(InstallmentStatus.PENDING);
            targetInstallment.setPaidAt(null);
        } else if (recalculatedPaid.compareTo(targetInstallment.getAmount().setScale(2, RoundingMode.HALF_UP)) >= 0) {
            targetInstallment.setStatus(InstallmentStatus.PAID);
        } else {
            targetInstallment.setStatus(InstallmentStatus.PARTIAL);
            targetInstallment.setPaidAt(null);
        }
        return targetInstallment;
    }

    private CreditInstallment resolveReversalTargetInstallment(List<CreditInstallment> activeInstallments,
                                                               List<CreditInstallment> allInstallments,
                                                               Long targetInstallmentId) {
        for (CreditInstallment installment : allInstallments) {
            if (targetInstallmentId.equals(installment.getId())) {
                return installment;
            }
        }

        for (CreditInstallment installment : activeInstallments) {
            if (targetInstallmentId.equals(installment.getId())) {
                return installment;
            }
        }

        Map<Long, List<CreditInstallment>> restoredChildrenByInstallmentId = new HashMap<>();
        for (CreditInstallment installment : allInstallments) {
            Long restoredFromInstallmentId = installment.getRestoredFromInstallmentId();
            if (restoredFromInstallmentId == null) {
                continue;
            }
            restoredChildrenByInstallmentId
                    .computeIfAbsent(restoredFromInstallmentId, key -> new ArrayList<>())
                    .add(installment);
        }

        Long currentInstallmentId = targetInstallmentId;
        while (currentInstallmentId != null) {
            List<CreditInstallment> restoredChildren = restoredChildrenByInstallmentId.get(currentInstallmentId);
            if (restoredChildren == null || restoredChildren.isEmpty()) {
                break;
            }

            CreditInstallment latestChild = null;
            for (CreditInstallment restoredChild : restoredChildren) {
                if (isActiveInstallment(restoredChild)) {
                    for (CreditInstallment activeInstallment : activeInstallments) {
                        if (restoredChild.getId().equals(activeInstallment.getId())) {
                            return activeInstallment;
                        }
                    }
                }
                if (latestChild == null || compareInstallmentIds(restoredChild.getId(), latestChild.getId()) > 0) {
                    latestChild = restoredChild;
                }
            }

            currentInstallmentId = latestChild != null ? latestChild.getId() : null;
        }

        throw new InvalidSaleException("No se encontro la cuota restaurada para recalcular la anulacion");
    }

    private void applyReversalToAllocations(List<PaymentAllocation> allocations,
                                            CreditPayment payment,
                                            CreditInstallment targetInstallment) {
        Long reversalOfPaymentId = payment.getReversalOfPaymentId();
        if (reversalOfPaymentId == null || targetInstallment == null) {
            return;
        }

        BigDecimal remainingCollected = payment.getAmount() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : payment.getAmount().abs().setScale(2, RoundingMode.HALF_UP);
        BigDecimal remainingImpact = payment.getImpactAmount() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : payment.getImpactAmount().abs().setScale(2, RoundingMode.HALF_UP);

        for (int index = 0; index < allocations.size(); index++) {
            PaymentAllocation allocation = allocations.get(index);
            if (!reversalOfPaymentId.equals(allocation.paymentId())
                    || !targetInstallment.getId().equals(allocation.installmentId())) {
                continue;
            }
            if (remainingCollected.compareTo(BigDecimal.ZERO) <= 0
                    && remainingImpact.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }

            BigDecimal collectedToReverse = allocation.collectedAmount().min(remainingCollected).setScale(2, RoundingMode.HALF_UP);
            BigDecimal impactToReverse = allocation.impactAmount().min(remainingImpact).setScale(2, RoundingMode.HALF_UP);
            allocations.set(
                    index,
                    new PaymentAllocation(
                            allocation.paymentId(),
                            allocation.paidAt(),
                            allocation.installmentId(),
                            allocation.installmentNumber(),
                            allocation.paymentMethod(),
                            allocation.carriedForward(),
                            allocation.collectedAmount().subtract(collectedToReverse).setScale(2, RoundingMode.HALF_UP),
                            allocation.impactAmount().subtract(impactToReverse).setScale(2, RoundingMode.HALF_UP)
                    )
            );
            remainingCollected = remainingCollected.subtract(collectedToReverse).setScale(2, RoundingMode.HALF_UP);
            remainingImpact = remainingImpact.subtract(impactToReverse).setScale(2, RoundingMode.HALF_UP);
        }
    }

    private boolean hasCurrentPaymentImpact(List<PaymentAllocation> impactedAllocations) {
        if (impactedAllocations == null || impactedAllocations.isEmpty()) {
            return false;
        }
        return impactedAllocations.stream().anyMatch(allocation ->
                (allocation.impactAmount() != null && allocation.impactAmount().compareTo(BigDecimal.ZERO) > 0)
                        || (allocation.collectedAmount() != null && allocation.collectedAmount().compareTo(BigDecimal.ZERO) > 0)
        );
    }

    private List<PaymentAllocation> resolveImpactedAllocationsForVoid(List<PaymentAllocation> installmentAllocations) {
        if (installmentAllocations == null || installmentAllocations.isEmpty()) {
            return List.of();
        }
        return installmentAllocations.stream()
                .filter(allocation -> allocation.installmentId() != null)
                .toList();
    }

    private List<CreditInstallment> resolveReplayPaymentInstallments(List<CreditInstallment> eligibleInstallments,
                                                                     CreditPayment payment) {
        List<Long> selectedInstallmentIds = parseInstallmentIds(payment.getInstallmentIds());
        if (!selectedInstallmentIds.isEmpty()) {
            return installmentsFromFirstSelectedId(eligibleInstallments, selectedInstallmentIds);
        }

        List<Integer> selectedInstallmentNumbers = parseInstallmentNumbers(payment.getAllocationSummary());
        if (selectedInstallmentNumbers.isEmpty()) {
            return eligibleInstallments;
        }
        return installmentsFromFirstSelectedNumber(eligibleInstallments, selectedInstallmentNumbers);
    }

    private List<CreditInstallment> installmentsFromFirstSelectedId(List<CreditInstallment> installments,
                                                                    List<Long> selectedInstallmentIds) {
        for (int index = 0; index < installments.size(); index++) {
            if (selectedInstallmentIds.contains(installments.get(index).getId())) {
                return installments.subList(index, installments.size());
            }
        }
        return installments;
    }

    private List<CreditInstallment> installmentsFromFirstSelectedNumber(List<CreditInstallment> installments,
                                                                        List<Integer> selectedInstallmentNumbers) {
        for (int index = 0; index < installments.size(); index++) {
            if (selectedInstallmentNumbers.contains(installments.get(index).getInstallmentNumber())) {
                return installments.subList(index, installments.size());
            }
        }
        return installments;
    }

    private String serializeInstallmentIds(List<Long> installmentIds) {
        if (installmentIds == null || installmentIds.isEmpty()) {
            return null;
        }
        String serialized = installmentIds.stream()
                .filter(id -> id != null && id > 0)
                .map(String::valueOf)
                .distinct()
                .reduce((left, right) -> left + "," + right)
                .orElse(null);
        return trimToNull(serialized);
    }

    private Set<Long> selectedInstallmentIds(List<Long> installmentIds) {
        if (installmentIds == null || installmentIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> selectedInstallmentIds = new HashSet<>();
        for (Long installmentId : installmentIds) {
            if (installmentId != null && installmentId > 0) {
                selectedInstallmentIds.add(installmentId);
            }
        }
        return selectedInstallmentIds;
    }

    private boolean isExplicitlySelectedInstallment(CreditInstallment installment, Set<Long> selectedInstallmentIds) {
        return installment != null
                && installment.getId() != null
                && selectedInstallmentIds != null
                && selectedInstallmentIds.contains(installment.getId());
    }

    private List<Long> parseInstallmentIds(String rawInstallmentIds) {
        String normalized = trimToNull(rawInstallmentIds);
        if (normalized == null) {
            return List.of();
        }
        List<Long> installmentIds = new ArrayList<>();
        for (String token : normalized.split(",")) {
            try {
                long id = Long.parseLong(token.trim());
                if (id > 0) {
                    installmentIds.add(id);
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed legacy tokens and fall back to normal replay.
            }
        }
        return installmentIds;
    }

    private List<Integer> parseInstallmentNumbers(String allocationSummary) {
        String normalized = trimToNull(allocationSummary);
        if (normalized == null) {
            return List.of();
        }
        List<Integer> installmentNumbers = new ArrayList<>();
        Matcher matcher = ALLOCATION_INSTALLMENT_PATTERN.matcher(normalized);
        while (matcher.find()) {
            try {
                int number = Integer.parseInt(matcher.group(1));
                if (number > 0 && !installmentNumbers.contains(number)) {
                    installmentNumbers.add(number);
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed summary fragments and keep parsing the rest.
            }
        }
        return installmentNumbers;
    }

    private int compareInstallmentIds(Long leftId, Long rightId) {
        if (leftId == null && rightId == null) {
            return 0;
        }
        if (leftId == null) {
            return -1;
        }
        if (rightId == null) {
            return 1;
        }
        return leftId.compareTo(rightId);
    }

    private boolean isActiveInstallment(CreditInstallment installment) {
        return !installment.isVoided() && installment.getStatus() != InstallmentStatus.VOID;
    }

    private List<CreditInstallment> replayEligibleInstallments(List<CreditInstallment> activeInstallments,
                                                               Set<Long> disabledInstallmentIds) {
        return activeInstallments.stream()
                .filter(installment -> installment.getId() != null && !disabledInstallmentIds.contains(installment.getId()))
                .toList();
    }

    private void updateReplayAvailability(Set<Long> disabledInstallmentIds,
                                          Map<Long, CreditInstallment> replayInstallmentsById,
                                          CreditInstallment reversalTarget) {
        if (reversalTarget == null) {
            return;
        }
        if (reversalTarget.getRestoredFromInstallmentId() != null) {
            disabledInstallmentIds.remove(reversalTarget.getId());
            disabledInstallmentIds.add(reversalTarget.getRestoredFromInstallmentId());
            return;
        }
        CreditInstallment restoredChild = replayInstallmentsById.values().stream()
                .filter(installment -> reversalTarget.getId().equals(installment.getRestoredFromInstallmentId()))
                .findFirst()
                .orElse(null);
        if (restoredChild != null) {
            disabledInstallmentIds.remove(restoredChild.getId());
            disabledInstallmentIds.add(reversalTarget.getId());
        }
    }

    private CreditInstallment copyInstallmentForReplay(CreditInstallment source) {
        CreditInstallment copy = new CreditInstallment();
        copy.setId(source.getId());
        copy.setAccount(source.getAccount());
        copy.setInstallmentNumber(source.getInstallmentNumber());
        copy.setDueDate(source.getDueDate());
        copy.setAmount(source.getAmount().setScale(2, RoundingMode.HALF_UP));
        copy.setCashAmount(source.getCashAmount());
        copy.setPaidAmount(
                source.getPaidAmount() == null
                        ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                        : source.getPaidAmount().setScale(2, RoundingMode.HALF_UP)
        );
        copy.setStatus(source.getStatus());
        copy.setPaidAt(source.getPaidAt());
        copy.setVoided(source.isVoided());
        copy.setRestoredFromInstallmentId(source.getRestoredFromInstallmentId());
        return copy;
    }

    @Override
    public long countMoroseClients() {
        return creditInstallmentRepository
                .findByStatusInAndDueDateBefore(
                        List.of(InstallmentStatus.PENDING, InstallmentStatus.PARTIAL),
                        LocalDate.now()
                )
                .stream()
                .filter(inst -> isVisibleAccount(inst.getAccount()))
                .map(inst -> inst.getAccount().getClient().getId())
                .distinct()
                .count();
    }

    @Override
    public List<MorositySummary> getMorosity(MorosityLevel levelFilter) {
        return getMorosity(levelFilter, null);
    }

    @Override
    public List<MorositySummary> getMorosity(MorosityLevel levelFilter, Long requestedSellerId) {
        LocalDate today = LocalDate.now();
        boolean admin = isCurrentUserAdmin();
        // FILTRO VENDEDOR BACKEND
        Long sellerId = admin ? normalizeFilterId(requestedSellerId) : currentUserId();
        List<CreditAccount> accounts = admin
                ? creditAccountRepository.findAll().stream()
                    .filter(this::isVisibleAccount)
                    .toList()
                : sellerId == null ? List.of() : creditAccountRepository.findBySale_Seller_Id(sellerId).stream()
                    .filter(this::isVisibleAccount)
                    .toList();
        if (admin && sellerId != null) {
            accounts = accounts.stream()
                    .filter(account -> account.getSale() != null
                            && account.getSale().getSeller() != null
                            && sellerId.equals(account.getSale().getSeller().getId()))
                    .toList();
        }

        Map<Long, ClientAggregate> aggregates = new HashMap<>();
        for (CreditAccount account : accounts) {
            Long clientId = account.getClient().getId();
            aggregates.putIfAbsent(clientId, new ClientAggregate(account.getClient()));
            aggregates.get(clientId).registerSeller(sellerDisplay(account));
        }

        creditInstallmentRepository
                .findByStatusInAndDueDateBefore(
                        List.of(InstallmentStatus.PENDING, InstallmentStatus.PARTIAL),
                        today
                )
                .forEach(installment -> {
                    if (!isVisibleAccount(installment.getAccount())) {
                        return;
                    }
                    Long installmentSellerId = installment.getAccount().getSale() == null
                            || installment.getAccount().getSale().getSeller() == null
                            ? null
                            : installment.getAccount().getSale().getSeller().getId();
                    if (sellerId != null && !sellerId.equals(installmentSellerId)) {
                        return;
                    }
                    if (!admin && sellerId == null) {
                        return;
                    }
                    Long clientId = installment.getAccount().getClient().getId();
                    ClientAggregate agg = aggregates.computeIfAbsent(
                            clientId, id -> new ClientAggregate(installment.getAccount().getClient())
                    );
                    agg.registerSeller(sellerDisplay(installment.getAccount()));
                    long days = ChronoUnit.DAYS.between(installment.getDueDate(), today);
                    if (days > agg.maxDaysOverdue) {
                        agg.maxDaysOverdue = days;
                    }
                    BigDecimal paidAmount =
                            installment.getPaidAmount() == null ? BigDecimal.ZERO : installment.getPaidAmount();
                    BigDecimal remaining = installment.getAmount().subtract(paidAmount);
                    if (remaining.compareTo(BigDecimal.ZERO) > 0) {
                        agg.amountDue = agg.amountDue.add(remaining);
                    }
                });

        List<MorositySummary> result = new ArrayList<>();
        for (ClientAggregate agg : aggregates.values()) {
            MorosityLevel level = resolveLevel(agg.maxDaysOverdue);
            if (levelFilter != null && level != levelFilter) {
                continue;
            }
            result.add(new MorositySummary(
                    agg.client,
                    agg.sellerDisplay(),
                    agg.maxDaysOverdue,
                    agg.amountDue.setScale(2, RoundingMode.HALF_UP),
                    level
            ));
        }

        result.sort(Comparator.comparing(MorositySummary::getDaysOverdue).reversed());
        return result;
    }

    private Long normalizeFilterId(Long value) {
        return value == null || value <= 0 ? null : value;
    }

    private String sellerDisplay(CreditAccount account) {
        if (account == null || account.getSale() == null || account.getSale().getSeller() == null) {
            return "-";
        }
        String firstName = account.getSale().getSeller().getFirstName();
        String lastName = account.getSale().getSeller().getLastName();
        String fullName = ((firstName == null ? "" : firstName.trim()) + " "
                + (lastName == null ? "" : lastName.trim())).trim();
        if (!fullName.isEmpty()) {
            return fullName;
        }
        String email = account.getSale().getSeller().getEmail();
        return email == null || email.isBlank() ? "-" : email;
    }

    private CreditAccount requireVisibleAccount(CreditAccount account) {
        if (!isVisibleAccount(account)) {
            throw new InvalidSaleException("La cuenta vinculada a una venta anulada ya no esta disponible");
        }
        return account;
    }

    private boolean isVisibleAccount(CreditAccount account) {
        return account != null
                && account.getStatus() != AccountStatus.VOID
                && (account.getSale() == null || account.getSale().getStatus() != SaleStatus.VOID);
    }

    private boolean isCurrentUserAdmin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    private Long currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return null;
        }
        return userRepository.findByEmail(authentication.getName())
                .map(user -> user.getId())
                .orElse(null);
    }

    private MorosityLevel resolveLevel(long daysOverdue) {
        if (daysOverdue <= 0) {
            return MorosityLevel.BUENO;
        }
        if (daysOverdue <= 7) {
            return MorosityLevel.MEDIO;
        }
        return MorosityLevel.ALTO;
    }

    private static class ClientAggregate {
        private final com.sales.maidav.model.client.Client client;
        private final java.util.Set<String> sellerNames = new java.util.LinkedHashSet<>();
        private long maxDaysOverdue = 0;
        private BigDecimal amountDue = BigDecimal.ZERO;

        private ClientAggregate(com.sales.maidav.model.client.Client client) {
            this.client = client;
        }

        private void registerSeller(String sellerName) {
            if (sellerName != null && !sellerName.isBlank()) {
                sellerNames.add(sellerName);
            }
        }

        private String sellerDisplay() {
            return sellerNames.isEmpty() ? "-" : String.join(", ", sellerNames);
        }
    }

    private record PaymentApplicationResult(BigDecimal impactAmount,
                                            Map<Integer, String> paymentReferences,
                                            List<PaymentAllocation> allocations) {
    }

    private record ReplayResult(Map<Long, CreditInstallment> installmentsById,
                                List<PaymentAllocation> allocations) {
    }

    private record WarningPresentation(String actionLabel, int priority, String priorityLabel) {
    }

    private record PaymentAllocation(Long paymentId,
                                     LocalDate paidAt,
                                     Long installmentId,
                                     Integer installmentNumber,
                                     PaymentCollectionMethod paymentMethod,
                                     boolean carriedForward,
                                     BigDecimal collectedAmount,
                                     BigDecimal impactAmount) {
    }

    private String buildAllocationSummary(Map<Integer, String> paymentReferences) {
        if (paymentReferences == null || paymentReferences.isEmpty()) {
            return null;
        }
        StringBuilder summary = new StringBuilder();
        int totalReferences = paymentReferences.size();
        int includedReferences = 0;
        for (String reference : paymentReferences.values()) {
            if (reference == null || reference.isBlank()) {
                continue;
            }
            String separator = summary.length() == 0 ? "" : " | ";
            if (summary.length() + separator.length() + reference.length() > ALLOCATION_SUMMARY_MAX_LENGTH) {
                break;
            }
            summary.append(separator).append(reference);
            includedReferences++;
        }
        if (includedReferences < totalReferences) {
            String hiddenReferences = " | +" + (totalReferences - includedReferences) + " cuota(s)";
            if (summary.length() + hiddenReferences.length() <= ALLOCATION_SUMMARY_MAX_LENGTH) {
                summary.append(hiddenReferences);
            }
        }
        return summary.toString();
    }

    private String buildPaymentReference(CreditAccount account,
                                         CreditInstallment installment,
                                         PaymentCollectionMethod paymentMethod,
                                         LocalDate paidAt,
                                         BigDecimal collectedApplied,
                                         BigDecimal remainingAfterAllocation,
                                         boolean carriedForward,
                                         boolean fullPayment) {
        boolean cashValue = !carriedForward && CreditPaymentPricingSupport.usesCashValue(
                paymentMethod,
                account.getPaymentFrequency(),
                installment.getDueDate(),
                paidAt
        );
        StringBuilder reference = new StringBuilder("Cuota #")
                .append(installment.getInstallmentNumber())
                .append(": ");
        if (carriedForward) {
            reference.append("recibe ")
                    .append(formatMoney(collectedApplied))
                    .append(" por saldo a favor");
        } else {
            reference.append("se aplican ")
                    .append(formatMoney(collectedApplied));
        }
        if (fullPayment) {
            reference.append(" y queda saldada");
        } else {
            reference.append(" y quedan ")
                    .append(formatMoney(remainingAfterAllocation))
                    .append(" pendientes");
        }
        reference.append(cashValue ? " (valor contado)" : " (valor financiado)");
        return reference.toString();
    }

    private String formatMoney(BigDecimal amount) {
        BigDecimal normalizedAmount = amount == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : amount.setScale(2, RoundingMode.HALF_UP);
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(new Locale("es", "AR"));
        symbols.setDecimalSeparator(',');
        symbols.setGroupingSeparator('.');
        DecimalFormat decimalFormat = new DecimalFormat("#,##0.00", symbols);
        decimalFormat.setRoundingMode(RoundingMode.HALF_UP);
        return "$ " + decimalFormat.format(normalizedAmount);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

