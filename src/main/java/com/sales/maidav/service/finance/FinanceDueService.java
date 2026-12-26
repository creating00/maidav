package com.sales.maidav.service.finance;

import com.sales.maidav.model.finance.FinanceDue;
import com.sales.maidav.model.finance.FinanceDue.Kind;
import com.sales.maidav.model.finance.FinanceDueRevision;
import com.sales.maidav.model.purchase.Purchase;
import com.sales.maidav.model.sale.AccountStatus;
import com.sales.maidav.model.sale.CreditAccount;
import com.sales.maidav.model.sale.PaymentCollectionMethod;
import com.sales.maidav.repository.finance.FinanceDueRepository;
import com.sales.maidav.service.sale.CreditAccountService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional
public class FinanceDueService {
    private final FinanceDueRepository repository;
    private final CreditAccountService creditAccounts;
    private final EntityManager entityManager;

    public void schedulePurchase(Purchase purchase, Kind kind, LocalDate dueOn, String reference, String username) {
        FinanceDue due = newDue(kind, purchase.getPurchaseDate(), dueOn, reference, username);
        due.setPurchaseId(purchase.getId());
        due.setAmount(purchase.getTotalAmount());
        due.setCounterparty(purchase.getProviderName());
        repository.save(due);
    }

    public void receiveCheque(Long accountId, BigDecimal amount, LocalDate dueOn, String reference,
                              String operationToken, String username) {
        if (amount == null || amount.signum() <= 0 || amount.precision() - amount.scale() > 10
                || amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("Ingresá un importe positivo con hasta dos decimales");
        }
        if (operationToken == null || !operationToken.matches("[a-zA-Z0-9-]{16,80}")) {
            throw new IllegalArgumentException("Volvé a buscar la cuenta para registrar el cheque");
        }
        CreditAccount account = visibleAccount(accountId);
        entityManager.refresh(account, LockModeType.PESSIMISTIC_WRITE);
        if (repository.findByAccountIdAndOperationToken(accountId, operationToken).isPresent()) return;
        validateAccountAmount(account, amount);
        FinanceDue due = newDue(Kind.RECEIVED_CHEQUE, LocalDate.now(), dueOn, reference, username);
        due.setAccountId(accountId);
        due.setAmount(amount);
        due.setCounterparty(account.getClient().getFirstName() + " " + account.getClient().getLastName());
        due.setOperationToken(operationToken);
        repository.save(due);
    }

    @Transactional(readOnly = true)
    public Page<FinanceDue> pending(int page, int size) {
        return repository.findBySettledOnIsNullAndRejectedOnIsNullOrderByDueOnAscIdAsc(PageRequest.of(Math.max(0, page), size));
    }

    @Transactional(readOnly = true)
    public Optional<FinanceDue> forPurchase(Long id) {
        return repository.findByPurchaseId(id);
    }

    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public void reschedule(Long id, LocalDate newDate, String username) {
        FinanceDue due = lockPending(id);
        validateDueDate(due.getRegisteredOn(), newDate);
        if (!due.getDueOn().equals(newDate)) {
            entityManager.persist(new FinanceDueRevision(id, due.getDueOn(), newDate, username));
            due.setDueOn(newDate);
        }
    }

    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public void settle(Long id, PaymentCollectionMethod method, String username) {
        FinanceDue due = lock(id);
        if (due.getSettledOn() != null) return;
        if (due.getRejectedOn() != null) throw new IllegalArgumentException("El cheque fue rechazado");
        if (due.getKind() == Kind.SUPPLIER_CREDIT) {
            if (method != PaymentCollectionMethod.CASH && method != PaymentCollectionMethod.BANK) {
                throw new IllegalArgumentException("Seleccioná cómo pagaste la cuenta corriente");
            }
            due.setSettlementMethod(method.name());
        } else {
            due.setSettlementMethod("CHEQUE");
        }
        if (due.getKind() == Kind.RECEIVED_CHEQUE) {
            CreditAccount account = visibleAccount(due.getAccountId());
            entityManager.refresh(account, LockModeType.PESSIMISTIC_WRITE);
            validateAccountAmount(account, due.getAmount());
            var payment = creditAccounts.registerPayment(due.getAccountId(), due.getAmount(), null, username,
                    PaymentCollectionMethod.BANK, "finance-cheque-" + id);
            due.setCreditPaymentId(payment.getId());
        }
        due.setSettledOn(LocalDate.now());
        due.setSettledBy(username);
    }

    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public void reject(Long id, String username) {
        FinanceDue due = lockPending(id);
        if (due.getKind() != Kind.RECEIVED_CHEQUE) throw new IllegalArgumentException("Seleccioná un cheque recibido");
        due.setRejectedOn(LocalDate.now());
        due.setRejectedBy(username);
    }

    private CreditAccount visibleAccount(Long id) {
        try {
            return creditAccounts.findById(id);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Cuenta no disponible para registrar el cheque");
        }
    }

    private FinanceDue lock(Long id) {
        return repository.findForUpdate(id).orElseThrow(() -> new IllegalArgumentException("Vencimiento inexistente"));
    }

    private FinanceDue lockPending(Long id) {
        FinanceDue due = lock(id);
        if (!due.isPending()) throw new IllegalArgumentException("El vencimiento ya está cerrado");
        return due;
    }

    private FinanceDue newDue(Kind kind, LocalDate registeredOn, LocalDate dueOn, String reference, String username) {
        validateDueDate(registeredOn, dueOn);
        String trimmed = reference == null ? null : reference.strip();
        if (trimmed != null && trimmed.length() > 100) throw new IllegalArgumentException("La referencia admite hasta 100 caracteres");
        FinanceDue due = new FinanceDue();
        due.setKind(kind);
        due.setRegisteredOn(registeredOn);
        due.setDueOn(dueOn);
        due.setReference(trimmed);
        due.setRegisteredBy(username);
        return due;
    }

    private void validateDueDate(LocalDate registeredOn, LocalDate dueOn) {
        if (dueOn == null || dueOn.isBefore(registeredOn) || dueOn.getYear() > 9999) {
            throw new IllegalArgumentException("Ingresá un vencimiento igual o posterior a la fecha de registro");
        }
    }

    private void validateAccountAmount(CreditAccount account, BigDecimal amount) {
        if (account.getStatus() != AccountStatus.OPEN || amount.compareTo(account.getBalance()) > 0) {
            throw new IllegalArgumentException("El importe debe estar dentro del saldo de una cuenta abierta");
        }
    }
}
