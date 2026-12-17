package com.sales.maidav.web.controller.web;

import com.sales.maidav.repository.sale.CreditInstallmentRepository;
import com.sales.maidav.repository.sale.CreditPaymentRepository;
import com.sales.maidav.repository.sale.SaleItemRepository;
import com.sales.maidav.model.sale.AccountStatus;
import com.sales.maidav.model.sale.CreditAccount;
import com.sales.maidav.model.sale.CreditInstallment;
import com.sales.maidav.model.sale.InstallmentStatus;
import com.sales.maidav.model.sale.PaymentCollectionMethod;
import com.sales.maidav.model.sale.PaymentFrequency;
import com.sales.maidav.model.sale.SaleItem;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.service.sale.CreditPaymentPricingSupport;
import com.sales.maidav.service.export.CreditAccountExportService;
import com.sales.maidav.service.sale.CreditAccountService;
import com.sales.maidav.service.sale.InvalidSaleException;
import com.sales.maidav.service.sale.MoraWarningInfo;
import com.sales.maidav.service.settings.CompanySettingsService;
import com.sales.maidav.service.user.UserService;
import com.sales.maidav.util.SearchTextNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Controller
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class CreditAccountController {

    private static final int ACCOUNT_PAGE_SIZE = 5;

    private final CreditAccountService creditAccountService;
    private final CreditInstallmentRepository creditInstallmentRepository;
    private final CreditPaymentRepository creditPaymentRepository;
    private final CompanySettingsService companySettingsService;
    private final SaleItemRepository saleItemRepository;
    private final UserService userService;
    private final CreditAccountExportService creditAccountExportService;

    @GetMapping
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(required = false) Long sellerId,
                       @RequestParam(required = false, defaultValue = "false") boolean priorityFirst,
                       @RequestParam(defaultValue = "0") Integer page,
                       Authentication authentication,
                       Model model) {
        List<CreditAccount> accounts = filteredAccounts(q, sellerId, authentication);
        Long effectiveSellerId = resolveSellerFilter(authentication, sellerId);
        Map<Long, MoraWarningInfo> moraWarnings = new HashMap<>();
        if (priorityFirst) {
            for (CreditAccount account : accounts) {
                moraWarnings.put(account.getId(), creditAccountService.getMoraWarning(account.getId()));
            }
        }
        List<CreditAccount> sortedAccounts = accounts.stream()
                .sorted(resolveAccountComparator(moraWarnings, priorityFirst))
                .toList();
        int totalPages = (int) Math.ceil((double) sortedAccounts.size() / ACCOUNT_PAGE_SIZE);
        int requestedPage = page == null || page < 0 ? 0 : page;
        int currentPage = totalPages == 0 ? 0 : Math.min(requestedPage, totalPages - 1);
        int fromIndex = currentPage * ACCOUNT_PAGE_SIZE;
        int toIndex = Math.min(fromIndex + ACCOUNT_PAGE_SIZE, sortedAccounts.size());
        List<CreditAccount> pageAccounts = sortedAccounts.subList(fromIndex, toIndex);

        Map<Long, BigDecimal> currentInstallments = new HashMap<>();
        Map<Long, String> dueSchedules = new HashMap<>();
        for (CreditAccount account : pageAccounts) {
            if (!moraWarnings.containsKey(account.getId())) {
                moraWarnings.put(account.getId(), creditAccountService.getMoraWarning(account.getId()));
            }
            BigDecimal currentAmount = creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(account.getId()).stream()
                    .filter(installment -> installment.getStatus() != InstallmentStatus.PAID)
                    .filter(installment -> installment.getStatus() != InstallmentStatus.VOID)
                    .filter(installment -> !installment.isVoided())
                    .findFirst()
                    .map(installment -> remainingAmount(installment.getAmount(), installment.getPaidAmount()))
                    .orElse(null);
            currentInstallments.put(account.getId(), currentAmount);
            dueSchedules.put(account.getId(), formatDueSchedule(account));
        }
        Map<Long, List<AccountProductItemView>> productsByAccount = buildProductsByAccount(pageAccounts);
        model.addAttribute("q", q);
        model.addAttribute("sellerId", effectiveSellerId);
        model.addAttribute("priorityFirst", priorityFirst);
        model.addAttribute("currentPage", currentPage);
        model.addAttribute("totalPages", totalPages);
        model.addAttribute("pageSize", ACCOUNT_PAGE_SIZE);
        model.addAttribute("totalAccounts", sortedAccounts.size());
        // FILTRO VENDEDOR FRONTEND
        model.addAttribute("sellerOptions", sellerOptions(authentication));
        model.addAttribute("accounts", pageAccounts);
        model.addAttribute("currentInstallments", currentInstallments);
        model.addAttribute("dueSchedules", dueSchedules);
        model.addAttribute("clientGroups", buildClientGroups(pageAccounts, currentInstallments, dueSchedules, productsByAccount, moraWarnings, priorityFirst));
        model.addAttribute("isAdmin", isAdmin(authentication));
        return "pages/accounts/index";
    }

    @GetMapping("/export")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String q,
                                         @RequestParam(required = false) Long sellerId,
                                         Authentication authentication) {
        byte[] workbook = creditAccountExportService.export(filteredAccounts(q, sellerId, authentication));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=cuentas_credito.xlsx")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(workbook);
    }

    private List<CreditAccount> filteredAccounts(String q, Long sellerId, Authentication authentication) {
        List<CreditAccount> accounts = creditAccountService.findAll();
        Long effectiveSellerId = resolveSellerFilter(authentication, sellerId);
        if (effectiveSellerId != null) {
            // FILTRO POR VENDEDOR
            // FILTRO VENDEDOR BACKEND
            accounts = accounts.stream()
                    .filter(account -> account.getSale() != null
                            && account.getSale().getSeller() != null
                            && effectiveSellerId.equals(account.getSale().getSeller().getId()))
                    .toList();
        }
        if (q != null && !q.isBlank()) {
            String term = SearchTextNormalizer.normalize(q);
            accounts = accounts.stream()
                    .filter(a -> contains(String.valueOf(a.getId()), term)
                            || contains(a.getAccountNumber(), term)
                            || contains(a.getClient() != null ? a.getClient().getNationalId() : null, term)
                            || contains(a.getClient() != null ? a.getClient().getFirstName() : null, term)
                            || contains(a.getClient() != null ? a.getClient().getLastName() : null, term)
                            || contains(a.getStatus() != null ? a.getStatus().name() : null, term))
                    .toList();
        }
        return accounts;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String detail(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        CreditAccount account;
        try {
            account = creditAccountService.findById(id);
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
            return "redirect:/accounts";
        }
        List<CreditInstallment> installments =
                creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(id);
        List<CreditInstallment> activeInstallments = installments.stream()
                .filter(installment -> installment.getStatus() != InstallmentStatus.VOID)
                .filter(installment -> !installment.isVoided())
                .toList();
        List<CreditInstallment> voidedInstallments = installments.stream()
                .filter(installment -> installment.getStatus() == InstallmentStatus.VOID || installment.isVoided())
                .toList();
        Map<Long, BigDecimal> carryForwardAmounts = creditAccountService.getAppliedCarryForwardAmounts(id);
        Map<Long, BigDecimal> appliedCashAmounts = creditAccountService.getAppliedCashAmounts(id);
        if (appliedCashAmounts == null) {
            appliedCashAmounts = Map.of();
        }
        BigDecimal currentInstallment = null;
        Integer currentInstallmentNumber = null;
        BigDecimal currentInstallmentCashAmount = null;
        BigDecimal currentInstallmentCarryForwardAmount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal currentInstallmentExpiredCash = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        Boolean currentInstallmentCashPricing = null;
        Long currentInstallmentDaysOverdue = null;
        Map<Long, BigDecimal> chargeAmounts = new HashMap<>();
        Map<Long, BigDecimal> financedAmounts = new HashMap<>();
        Map<Long, Boolean> cashPricingAvailable = new HashMap<>();
        Map<Long, BigDecimal> expiredCashAmounts = new HashMap<>();
        BigDecimal cashRecargo = resolveCashRecargo();
        for (CreditInstallment installment : activeInstallments) {
            BigDecimal remaining = remainingAmount(installment.getAmount(), installment.getPaidAmount());
            boolean usesCashValue = CreditPaymentPricingSupport.usesCashValue(
                    account.getPaymentFrequency(), installment.getDueDate(), LocalDate.now());
            BigDecimal fullCashAmount = resolveFullCashAmount(account, installment, cashRecargo);
            BigDecimal cashRemaining = fullCashAmount
                    .subtract(appliedCashAmounts.getOrDefault(installment.getId(), BigDecimal.ZERO))
                    .max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal chargeAmount = usesCashValue ? cashRemaining : remaining;
            chargeAmounts.put(installment.getId(), chargeAmount);
            financedAmounts.put(installment.getId(), remaining);
            cashPricingAvailable.put(installment.getId(), usesCashValue);
            BigDecimal expiredCashAmount = !usesCashValue && fullCashAmount.compareTo(BigDecimal.ZERO) > 0
                    ? fullCashAmount
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            expiredCashAmounts.put(installment.getId(), expiredCashAmount);
            if (currentInstallment == null
                    && installment.getStatus() != InstallmentStatus.PAID
                    && installment.getStatus() != InstallmentStatus.VOID
                    && !installment.isVoided()) {
                currentInstallment = remaining;
                currentInstallmentNumber = installment.getInstallmentNumber();
                currentInstallmentCashAmount = chargeAmount;
                currentInstallmentCarryForwardAmount = carryForwardAmounts.getOrDefault(
                        installment.getId(),
                        BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                );
                currentInstallmentExpiredCash = expiredCashAmount;
                currentInstallmentCashPricing = usesCashValue;
                currentInstallmentDaysOverdue = installment.getDueDate() == null
                        ? null
                        : Math.max(0, ChronoUnit.DAYS.between(installment.getDueDate(), LocalDate.now()));
            }
        }
        MoraWarningInfo moraWarning = creditAccountService.getMoraWarning(id);
        model.addAttribute("account", account);
        List<SaleItem> removedSaleItems = account.getSale() == null
                ? List.of()
                : saleItemRepository.findBySale_IdOrderByIdAsc(account.getSale().getId()).stream()
                        .filter(item -> !item.getProduct().isActive())
                        .toList();
        model.addAttribute("removedSaleItems", removedSaleItems);
        model.addAttribute("installments", installments);
        model.addAttribute("activeInstallments", activeInstallments);
        model.addAttribute("voidedInstallments", voidedInstallments);
        model.addAttribute("currentInstallmentAmount", currentInstallment);
        model.addAttribute("currentInstallmentNumber", currentInstallmentNumber);
        model.addAttribute("currentInstallmentCashAmount", currentInstallmentCashAmount);
        model.addAttribute("currentInstallmentCarryForwardAmount", currentInstallmentCarryForwardAmount);
        model.addAttribute("currentInstallmentExpiredCash", currentInstallmentExpiredCash);
        model.addAttribute("currentInstallmentCashPricing", currentInstallmentCashPricing);
        model.addAttribute("currentInstallmentDaysOverdue", currentInstallmentDaysOverdue);
        model.addAttribute("moraWarning", moraWarning);
        model.addAttribute("paymentFrequencyLabel", paymentFrequencyLabel(account));
        model.addAttribute("chargeAmounts", chargeAmounts);
        model.addAttribute("financedAmounts", financedAmounts);
        model.addAttribute("carryForwardAmounts", carryForwardAmounts);
        model.addAttribute("cashPricingAvailable", cashPricingAvailable);
        model.addAttribute("expiredCashAmounts", expiredCashAmounts);
        List<com.sales.maidav.model.sale.CreditPayment> accountPayments =
                creditPaymentRepository.findByAccount_IdOrderByPaidAtDescIdDesc(id);
        model.addAttribute(
                "payments",
                accountPayments.stream()
                        .filter(payment -> !payment.isReversal())
                        .toList()
        );
        model.addAttribute(
                "paymentAdjustments",
                accountPayments.stream()
                        .filter(com.sales.maidav.model.sale.CreditPayment::isReversal)
                        .toList()
        );
        model.addAttribute("paymentMethods", PaymentCollectionMethod.values());
        model.addAttribute("cashRecargo", cashRecargo);
        return "pages/accounts/detail";
    }

    @GetMapping("/by-sale/{saleId}")
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String detailBySale(@PathVariable Long saleId, RedirectAttributes redirectAttributes) {
        try {
            Long accountId = creditAccountService.findBySaleId(saleId).getId();
            return "redirect:/accounts/" + accountId;
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
            return "redirect:/sales";
        }
    }

    @PostMapping("/{id}/pay")
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String pay(@PathVariable Long id,
                      @RequestParam BigDecimal amount,
                      @RequestParam(required = false) java.util.List<Long> installmentIds,
                      @RequestParam(required = false, defaultValue = "BANK") PaymentCollectionMethod paymentMethod,
                      @RequestParam(required = false) String operationToken,
                      Authentication authentication,
                      RedirectAttributes redirectAttributes) {
        try {
            String registeredBy = authentication != null ? authentication.getName() : null;
            // VALIDACION BACKEND PAGO
            creditAccountService.registerPayment(id, amount, installmentIds, registeredBy, paymentMethod, operationToken);
            redirectAttributes.addFlashAttribute("successMessage", "Pago registrado correctamente");
        } catch (InvalidSaleException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/accounts/" + id;
    }

    @PostMapping("/bulk-pay")
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String bulkPay(@RequestParam String entries,
                          @RequestParam(required = false, defaultValue = "BANK") PaymentCollectionMethod paymentMethod,
                          Authentication authentication,
                          RedirectAttributes redirectAttributes) {
        List<String> successEntries = new ArrayList<>();
        List<String> errorEntries = new ArrayList<>();
        String registeredBy = authentication != null ? authentication.getName() : null;

        int lineNumber = 0;
        for (String rawLine : entries.split("\\r?\\n")) {
            lineNumber++;
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }

            try {
                BulkPaymentEntry entry = parseBulkPaymentEntry(line);
                creditAccountService.registerPayment(
                        entry.accountId(),
                        entry.amount(),
                        null,
                        registeredBy,
                        paymentMethod
                );
                successEntries.add("Credito " + entry.accountId() + ": $" + entry.amount());
            } catch (RuntimeException ex) {
                if ("Encabezado o fila vacia".equals(ex.getMessage())) {
                    continue;
                }
                errorEntries.add("Línea " + lineNumber + " (" + line + "): " + ex.getMessage());
            }
        }

        if (!successEntries.isEmpty()) {
            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    successEntries.size() + " pago(s) impactado(s): " + String.join(" | ", successEntries)
            );
        }
        if (!errorEntries.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage", String.join(" | ", errorEntries));
        }
        if (successEntries.isEmpty() && errorEntries.isEmpty()) {
            redirectAttributes.addFlashAttribute(
                    "errorMessage",
                    "Pegá al menos una línea con el formato: ID_CREDITO TAB/COMA/; MONTO"
            );
        }
        return "redirect:/accounts";
    }

    @PostMapping("/{id}/payments/{paymentId}/update")
    @PreAuthorize("hasAuthority('ARREARS_UPDATE_PAYMENT')")
    public String updatePayment(@PathVariable Long id,
                                @PathVariable Long paymentId,
                                @RequestParam BigDecimal amount,
                                @RequestParam LocalDate paidAt,
                                @RequestParam(required = false, defaultValue = "BANK") PaymentCollectionMethod paymentMethod,
                                RedirectAttributes redirectAttributes) {
        try {
            creditAccountService.updatePayment(id, paymentId, amount, paidAt, paymentMethod);
            redirectAttributes.addFlashAttribute("successMessage", "Pago actualizado correctamente");
        } catch (InvalidSaleException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/accounts/" + id;
    }

    @PostMapping("/{id}/installments/{installmentId}/void")
    @PreAuthorize("hasRole('ADMIN')")
    public String voidInstallment(@PathVariable Long id,
                                  @PathVariable Long installmentId,
                                  @RequestParam(required = false) String reason,
                                  Authentication authentication,
                                  RedirectAttributes redirectAttributes) {
        try {
            String voidedBy = authentication != null ? authentication.getName() : null;
            // SOLO ADMIN PUEDE ANULAR
            // ANULACION DE CUOTA
            // AUDITORIA ANULACION
            creditAccountService.voidInstallment(id, installmentId, voidedBy, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Cuota anulada correctamente");
        } catch (InvalidSaleException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/accounts/" + id;
    }

    @PostMapping("/{id}/close-day")
    @PreAuthorize("hasAuthority('ARREARS_READ')")
    public String closeDay(@PathVariable Long id,
                           RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("successMessage", "Rendicion procesada y cierre diario registrado");
        return "redirect:/accounts/" + id;
    }

    private BigDecimal remainingAmount(BigDecimal amount, BigDecimal paidAmount) {
        if (amount == null) {
            return null;
        }
        BigDecimal paid = paidAmount == null ? BigDecimal.ZERO : paidAmount;
        BigDecimal remaining = amount.subtract(paid);
        return remaining.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : remaining;
    }

    private String formatDueSchedule(CreditAccount account) {
        if (account.getPaymentFrequency() == null || account.getDueDays() == null) {
            return "-";
        }
        String[] parts = account.getDueDays().split(",");
        return switch (account.getPaymentFrequency()) {
            case DAILY -> "Diario (domingo excluido)";
            case WEEKLY -> "Semanal: " + dayOfWeekLabel(parts[0]);
            case BIWEEKLY -> "Quincenal: " + joinDaysOfMonth(parts);
            case MONTHLY -> "Mensual: " + joinDaysOfMonth(parts);
        };
    }

    private String joinDaysOfWeek(String[] parts) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null || parts[i].isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(dayOfWeekLabel(parts[i]));
        }
        return builder.length() == 0 ? "-" : builder.toString();
    }

    private String joinDaysOfMonth(String[] parts) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String value = parts[i] == null ? "" : parts[i].trim();
            if (value.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(" y ");
            }
            builder.append(value);
        }
        return builder.length() == 0 ? "-" : builder.toString();
    }

    private String dayOfWeekLabel(String raw) {
        if (raw == null) {
            return "-";
        }
        return switch (raw.trim().toUpperCase()) {
            case "MONDAY" -> "Lunes";
            case "TUESDAY" -> "Martes";
            case "WEDNESDAY" -> "Miercoles";
            case "THURSDAY" -> "Jueves";
            case "FRIDAY" -> "Viernes";
            case "SATURDAY" -> "Sabado";
            case "SUNDAY" -> "Domingo";
            default -> raw;
        };
    }

    private boolean contains(String value, String term) {
        return SearchTextNormalizer.contains(value, term);
    }

    private List<ClientGroupView> buildClientGroups(List<CreditAccount> accounts,
                                                    Map<Long, BigDecimal> currentInstallments,
                                                    Map<Long, String> dueSchedules,
                                                    Map<Long, List<AccountProductItemView>> productsByAccount,
                                                    Map<Long, MoraWarningInfo> moraWarnings,
                                                    boolean priorityFirst) {
        Map<Long, MutableClientGroup> groups = new LinkedHashMap<>();
        List<CreditAccount> sortedAccounts = accounts.stream()
                .sorted(resolveAccountComparator(moraWarnings, priorityFirst))
                .toList();

        for (CreditAccount account : sortedAccounts) {
            AccountBadge badge = resolveAccountBadge(account.getId());
            MutableClientGroup group = groups.computeIfAbsent(
                    account.getClient().getId(),
                    ignored -> new MutableClientGroup(
                            account.getClient().getFirstName() + " " + account.getClient().getLastName(),
                            account.getClient().getNationalId()
                    )
            );

            group.totalBalance = group.totalBalance.add(account.getBalance());
            if (account.getStatus() == AccountStatus.OPEN) {
                group.activeCredits++;
            }
            if (badge.priority > group.badge.priority) {
                group.badge = badge;
            }
            group.accounts.add(new ClientAccountItemView(
                    account.getId(),
                    account.getAccountNumber(),
                    account.getBalance(),
                    currentInstallments.get(account.getId()),
                    paymentFrequencyLabel(account),
                    dueSchedules.get(account.getId()),
                    badge.label,
                    badge.cssClass,
                    resolveSellerDisplay(account),
                    account.getClient() != null ? account.getClient().getPhone() : null,
                    productsByAccount.getOrDefault(account.getId(), List.of()),
                    moraWarnings.get(account.getId()),
                    resolveAccentClass(moraWarnings.get(account.getId()) != null ? moraWarnings.get(account.getId()).priority() : 1),
                    resolveActionClass(
                            moraWarnings.get(account.getId()) != null ? moraWarnings.get(account.getId()).actionLabel() : "CUOTA AL DIA",
                            moraWarnings.get(account.getId()) != null && moraWarnings.get(account.getId()).whatsappAvailable()
                    )
            ));
        }

        return groups.values().stream()
                .map(group -> new ClientGroupView(
                        group.clientName,
                        group.nationalId,
                        group.totalBalance,
                        group.activeCredits,
                        group.badge.label,
                        group.badge.cssClass,
                        group.accounts
                ))
                .sorted(resolveGroupComparator(priorityFirst))
                .toList();
    }

    private Comparator<CreditAccount> resolveAccountComparator(Map<Long, MoraWarningInfo> moraWarnings,
                                                               boolean priorityFirst) {
        Comparator<CreditAccount> defaultComparator = Comparator.comparing(
                        (CreditAccount account) -> ((account.getClient().getLastName() + " " + account.getClient().getFirstName()).trim()),
                        String.CASE_INSENSITIVE_ORDER
                )
                .thenComparing(CreditAccount::getId);
        if (!priorityFirst) {
            return defaultComparator;
        }
        return Comparator
                .comparingInt((CreditAccount account) -> resolveWarningPriority(moraWarnings.get(account.getId())))
                .reversed()
                .thenComparing(
                        account -> resolveWarningDueDate(moraWarnings.get(account.getId())),
                        Comparator.nullsLast(LocalDate::compareTo)
                )
                .thenComparing(defaultComparator);
    }

    private Comparator<ClientGroupView> resolveGroupComparator(boolean priorityFirst) {
        if (!priorityFirst) {
            return Comparator.comparing(ClientGroupView::clientName, String.CASE_INSENSITIVE_ORDER);
        }
        return Comparator
                .comparingInt((ClientGroupView group) -> group.accounts().stream()
                        .mapToInt(account -> resolveWarningPriority(account.moraWarning()))
                        .max()
                        .orElse(1))
                .reversed()
                .thenComparing(ClientGroupView::clientName, String.CASE_INSENSITIVE_ORDER);
    }

    private int resolveWarningPriority(MoraWarningInfo warning) {
        return warning == null ? 1 : warning.priority();
    }

    private LocalDate resolveWarningDueDate(MoraWarningInfo warning) {
        return warning == null ? null : warning.dueDate();
    }

    private Map<Long, List<AccountProductItemView>> buildProductsByAccount(List<CreditAccount> accounts) {
        if (accounts == null || accounts.isEmpty()) {
            return Map.of();
        }

        Map<Long, Long> saleIdToAccountId = new LinkedHashMap<>();
        for (CreditAccount account : accounts) {
            if (account.getSale() == null || account.getSale().getId() == null) {
                continue;
            }
            saleIdToAccountId.put(account.getSale().getId(), account.getId());
        }
        if (saleIdToAccountId.isEmpty()) {
            return Map.of();
        }

        Map<Long, List<AccountProductItemView>> productsByAccount = new LinkedHashMap<>();
        List<SaleItem> saleItems = saleItemRepository.findBySale_IdInOrderBySale_IdAscIdAsc(new ArrayList<>(saleIdToAccountId.keySet()));
        for (SaleItem saleItem : saleItems) {
            if (saleItem.getSale() == null || saleItem.getSale().getId() == null) {
                continue;
            }
            Long accountId = saleIdToAccountId.get(saleItem.getSale().getId());
            if (accountId == null) {
                continue;
            }
            productsByAccount.computeIfAbsent(accountId, ignored -> new ArrayList<>())
                    .add(new AccountProductItemView(
                            saleItem.getProduct() != null ? saleItem.getProduct().getProductCode() : null,
                            saleItem.getProduct() != null ? saleItem.getProduct().getDescription() : null,
                            saleItem.getQuantity(),
                            saleItem.getLineTotal()
                    ));
        }
        return productsByAccount;
    }

    private AccountBadge resolveAccountBadge(Long accountId) {
        List<CreditInstallment> installments = creditInstallmentRepository.findByAccount_IdOrderByInstallmentNumber(accountId);
        LocalDate today = LocalDate.now();
        long overdueDays = 0;
        long dueSoonDays = Long.MAX_VALUE;

        for (CreditInstallment installment : installments) {
            if (installment.getStatus() == InstallmentStatus.PAID || installment.getStatus() == InstallmentStatus.VOID || installment.isVoided() || installment.getDueDate() == null) {
                continue;
            }
            if (installment.getDueDate().isBefore(today)) {
                overdueDays = Math.max(overdueDays, java.time.temporal.ChronoUnit.DAYS.between(installment.getDueDate(), today));
            } else {
                long daysUntilDue = java.time.temporal.ChronoUnit.DAYS.between(today, installment.getDueDate());
                dueSoonDays = Math.min(dueSoonDays, daysUntilDue);
            }
        }

        if (overdueDays > 0) {
            return new AccountBadge("En mora · " + overdueDays + " dia(s)", "text-red-600", 3);
        }
        if (dueSoonDays != Long.MAX_VALUE && dueSoonDays <= 7) {
            return new AccountBadge("Pronto a vencer · " + dueSoonDays + " dia(s)", "text-amber-600", 2);
        }
        return new AccountBadge("Al dia", "text-emerald-600", 1);
    }

    private String resolveActionClass(String actionLabel, boolean whatsappAvailable) {
        if (!whatsappAvailable && !"CUOTA AL DIA".equals(actionLabel)) {
            return "bg-slate-300 text-slate-700";
        }
        return switch (actionLabel) {
            case "AVISAR MORA" -> "bg-rose-500 text-white hover:bg-rose-600";
            case "AVISAR VENCIMIENTO" -> "bg-amber-400 text-white hover:bg-amber-500";
            default -> "bg-slate-300 text-white";
        };
    }

    private String resolveAccentClass(int priority) {
        return switch (priority) {
            case 3 -> "border-l-red-500";
            case 2 -> "border-l-amber-400";
            default -> "border-l-sky-400";
        };
    }

    private String paymentFrequencyLabel(CreditAccount account) {
        if (account == null || account.getPaymentFrequency() == null) {
            return "-";
        }
        return switch (account.getPaymentFrequency()) {
            case DAILY -> "Diaria";
            case WEEKLY -> "Semanal";
            case BIWEEKLY -> "Quincenal";
            case MONTHLY -> "Mensual";
        };
    }

    private String resolveSellerDisplay(CreditAccount account) {
        if (account == null || account.getSale() == null || account.getSale().getSeller() == null) {
            return "-";
        }
        String firstName = account.getSale().getSeller().getFirstName();
        String lastName = account.getSale().getSeller().getLastName();
        String fullName = ((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)).trim();
        if (!fullName.isEmpty()) {
            return fullName;
        }
        String email = account.getSale().getSeller().getEmail();
        return email == null || email.isBlank() ? "-" : email;
    }

    private boolean isAdmin(Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    private Long resolveSellerFilter(Authentication authentication, Long sellerId) {
        if (isAdmin(authentication)) {
            return sellerId == null || sellerId <= 0 ? null : sellerId;
        }
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return null;
        }
        return userService.findByEmail(authentication.getName()).getId();
    }

    private List<SellerOption> sellerOptions(Authentication authentication) {
        if (isAdmin(authentication)) {
            return userService.findByRoleName("VENDEDOR").stream()
                    .map(user -> new SellerOption(user.getId(), sellerLabel(user)))
                    .toList();
        }
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return List.of();
        }
        var currentUser = userService.findByEmail(authentication.getName());
        return List.of(new SellerOption(currentUser.getId(), sellerLabel(currentUser)));
    }

    private String sellerLabel(com.sales.maidav.model.user.User user) {
        if (user == null) {
            return "-";
        }
        String firstName = user.getFirstName() == null ? "" : user.getFirstName().trim();
        String lastName = user.getLastName() == null ? "" : user.getLastName().trim();
        String fullName = (firstName + " " + lastName).trim();
        return fullName.isEmpty() ? user.getEmail() : fullName;
    }

    private BulkPaymentEntry parseBulkPaymentEntry(String line) {
        List<String> parts = splitBulkPaymentLine(line);
        if (parts.isEmpty() || isHeaderRow(parts)) {
            throw new IllegalArgumentException("Encabezado o fila vacia");
        }

        int accountIndex = findAccountIndex(parts);
        int amountIndex = findAmountIndex(parts, accountIndex);
        if (accountIndex < 0 || amountIndex < 0) {
            throw new IllegalArgumentException("Formato invalido. Use: ID_CREDITO y MONTO");
        }

        Long accountId;
        try {
            accountId = Long.parseLong(parts.get(accountIndex).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("El ID de credito debe ser numerico");
        }

        String rawAmount = parts.get(amountIndex).trim().replace(" ", "");
        if (rawAmount.contains(",") && rawAmount.contains(".")) {
            rawAmount = rawAmount.replace(".", "").replace(",", ".");
        } else if (rawAmount.contains(",")) {
            rawAmount = rawAmount.replace(",", ".");
        }

        BigDecimal amount;
        try {
            amount = new BigDecimal(rawAmount);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("El monto no es valido");
        }

        return new BulkPaymentEntry(accountId, amount);
    }

    private List<String> splitBulkPaymentLine(String line) {
        if (line.contains("\t")) {
            List<String> parts = new ArrayList<>();
            for (String part : line.split("\\t", -1)) {
                parts.add(part == null ? "" : part.trim());
            }
            return parts;
        }
        if (line.contains(";")) {
            String[] raw = line.split(";+", 2);
            return List.of(raw[0].trim(), raw.length > 1 ? raw[1].trim() : "");
        }
        if (line.matches("^\\S+\\s{2,}.+$")) {
            String[] raw = line.split("\\s{2,}", 2);
            return List.of(raw[0].trim(), raw.length > 1 ? raw[1].trim() : "");
        }
        if (line.contains(",")) {
            String[] raw = line.split(",", 2);
            return List.of(raw[0].trim(), raw.length > 1 ? raw[1].trim() : "");
        }
        return List.of(line.trim());
    }

    private boolean isHeaderRow(List<String> parts) {
        String normalized = String.join(" ", parts).toLowerCase(Locale.ROOT);
        return normalized.contains("credito") && normalized.contains("pago");
    }

    private int findAccountIndex(List<String> parts) {
        for (int i = 0; i < Math.min(parts.size(), 3); i++) {
            if (isInteger(parts.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private int findAmountIndex(List<String> parts, int accountIndex) {
        for (int i = accountIndex + 1; i < parts.size(); i++) {
            if (isDecimal(parts.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private boolean isInteger(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return !trimmed.isEmpty() && trimmed.matches("^\\d+$");
    }

    private boolean isDecimal(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim().replace(" ", "");
        return !trimmed.isEmpty() && trimmed.matches("^\\d+(?:[\\.,]\\d+)?$");
    }

    private BigDecimal resolveCashRecargo() {
        CompanySettings settings = companySettingsService.getSettings();
        BigDecimal recargo = settings.getCalcRecargo();
        if (recargo == null || recargo.compareTo(BigDecimal.ZERO) <= 0) {
            return new BigDecimal("1.26");
        }
        return recargo;
    }

    private BigDecimal chargeAmount(CreditAccount account, CreditInstallment installment) {
        return resolveChargeAmount(
                account,
                installment,
                remainingAmount(installment.getAmount(), installment.getPaidAmount()),
                LocalDate.now(),
                resolveCashRecargo()
        );
    }

    private BigDecimal resolveChargeAmount(CreditAccount account,
                                           CreditInstallment installment,
                                           BigDecimal remaining,
                                           LocalDate paymentDate,
                                           BigDecimal cashRecargo) {
        if (installment.getCashAmount() != null
                && installment.getCashAmount().compareTo(BigDecimal.ZERO) > 0
                && CreditPaymentPricingSupport.usesCashValue(
                account.getPaymentFrequency(),
                installment.getDueDate(),
                paymentDate
        )) {
            return prorateManualCashAmount(installment, remaining);
        }
        return CreditPaymentPricingSupport.resolveCollectedAmountDue(
                remaining,
                cashRecargo,
                account.getPaymentFrequency(),
                installment.getDueDate(),
                paymentDate
        );
    }

    private BigDecimal resolveFullCashAmount(CreditAccount account,
                                             CreditInstallment installment,
                                             BigDecimal cashRecargo) {
        if (account.getPaymentFrequency() == PaymentFrequency.DAILY) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        if (installment.getCashAmount() != null && installment.getCashAmount().compareTo(BigDecimal.ZERO) > 0) {
            return installment.getCashAmount().setScale(2, RoundingMode.HALF_UP);
        }
        return CreditPaymentPricingSupport.resolveInstallmentCashValue(
                installment.getAmount(),
                cashRecargo,
                account.getPaymentFrequency()
        );
    }

    private BigDecimal prorateManualCashAmount(CreditInstallment installment, BigDecimal remaining) {
        BigDecimal financedAmount = installment.getAmount() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : installment.getAmount().setScale(2, RoundingMode.HALF_UP);
        if (financedAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return installment.getCashAmount()
                .setScale(2, RoundingMode.HALF_UP)
                .multiply(remaining)
                .divide(financedAmount, 2, RoundingMode.HALF_UP);
    }

    private BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private static class MutableClientGroup {
        private final String clientName;
        private final String nationalId;
        private BigDecimal totalBalance = BigDecimal.ZERO;
        private int activeCredits = 0;
        private AccountBadge badge = new AccountBadge("Al dia", "text-emerald-600", 1);
        private final List<ClientAccountItemView> accounts = new ArrayList<>();

        private MutableClientGroup(String clientName, String nationalId) {
            this.clientName = clientName;
            this.nationalId = nationalId;
        }
    }

    private record AccountBadge(String label, String cssClass, int priority) {}
    private record ClientAccountItemView(Long id, String accountNumber, BigDecimal balance, BigDecimal currentInstallment,
                                         String paymentFrequency,
                                         String dueSchedule, String badgeLabel, String badgeClass,
                                         String sellerDisplay,
                                         String clientPhone,
                                         List<AccountProductItemView> products,
                                         MoraWarningInfo moraWarning,
                                         String accentClass,
                                         String actionClass) {}
    private record AccountProductItemView(String productCode, String description, Integer quantity, BigDecimal lineTotal) {}
    private record ClientGroupView(String clientName, String nationalId, BigDecimal totalBalance, int activeCredits,
                                   String badgeLabel, String badgeClass, List<ClientAccountItemView> accounts) {}
    private record BulkPaymentEntry(Long accountId, BigDecimal amount) {}
    private record SellerOption(Long id, String label) {}
}

