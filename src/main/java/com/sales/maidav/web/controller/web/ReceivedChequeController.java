package com.sales.maidav.web.controller.web;

import com.sales.maidav.service.finance.FinanceDueService;
import com.sales.maidav.service.sale.CreditAccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Controller
@RequestMapping("/collections/accounts/{id}/cheques")
@PreAuthorize("hasAuthority('ARREARS_READ')")
@RequiredArgsConstructor
public class ReceivedChequeController {
    private final CreditAccountService creditAccounts;
    private final FinanceDueService financeDues;

    @GetMapping("/new")
    public String form(@PathVariable Long id, Model model) {
        try {
            model.addAttribute("account", creditAccounts.findById(id));
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Cuenta no encontrada");
        }
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("operationToken", UUID.randomUUID().toString());
        return "pages/collections/cheque";
    }

    @PostMapping
    public String receive(@PathVariable Long id, @RequestParam BigDecimal amount,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueOn,
                          @RequestParam(required = false) String reference, @RequestParam String operationToken,
                          Authentication authentication, RedirectAttributes redirect) {
        try {
            financeDues.receiveCheque(id, amount, dueOn, reference, operationToken, authentication.getName());
            redirect.addFlashAttribute("dueSuccess", "Cheque recibido. El cobro se aplicará a la cuenta al acreditarlo.");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("dueError", ex.getMessage());
            redirect.addFlashAttribute("amount", amount);
            redirect.addFlashAttribute("dueOn", dueOn);
            redirect.addFlashAttribute("reference", reference);
        }
        return "redirect:/collections/accounts/" + id + "/cheques/new";
    }
}
