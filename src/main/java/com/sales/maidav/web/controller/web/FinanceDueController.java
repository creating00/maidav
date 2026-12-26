package com.sales.maidav.web.controller.web;

import com.sales.maidav.model.sale.PaymentCollectionMethod;
import com.sales.maidav.service.finance.FinanceDueService;
import com.sales.maidav.service.sale.InvalidSaleException;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;

@Controller
@RequestMapping("/finances/dues")
@RequiredArgsConstructor
public class FinanceDueController {
    private final FinanceDueService financeDues;

    @GetMapping
    @PreAuthorize("hasAuthority('FINANCE_READ')")
    public String list(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("dues", financeDues.pending(page, 20));
        model.addAttribute("today", LocalDate.now());
        return "pages/finances/dues";
    }

    @PostMapping("/{id}/reschedule")
    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public String reschedule(@PathVariable Long id,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueOn,
                             Authentication authentication, RedirectAttributes redirect) {
        return complete(() -> financeDues.reschedule(id, dueOn, authentication.getName()), "Vencimiento actualizado", redirect);
    }

    @PostMapping("/{id}/settle")
    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public String settle(@PathVariable Long id, @RequestParam(required = false) PaymentCollectionMethod method,
                         Authentication authentication, RedirectAttributes redirect) {
        return complete(() -> financeDues.settle(id, method, authentication.getName()), "Movimiento registrado", redirect);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('FINANCE_READ') and hasAuthority('FINANCE_DUE_UPDATE')")
    public String reject(@PathVariable Long id, Authentication authentication, RedirectAttributes redirect) {
        return complete(() -> financeDues.reject(id, authentication.getName()), "Cheque recibido marcado como rechazado", redirect);
    }

    private String complete(Runnable operation, String success, RedirectAttributes redirect) {
        try {
            operation.run();
            redirect.addFlashAttribute("dueSuccess", success);
        } catch (IllegalArgumentException | InvalidSaleException ex) {
            redirect.addFlashAttribute("dueError", ex.getMessage());
        }
        return "redirect:/finances/dues";
    }
}
