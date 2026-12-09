package com.sales.maidav.service.quote;

import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.quote.Quote;
import com.sales.maidav.model.quote.QuoteItem;
import com.sales.maidav.model.quote.QuotePlanOption;
import com.sales.maidav.model.quote.QuotePriceMode;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.model.user.User;
import com.sales.maidav.repository.product.ProductRepository;
import com.sales.maidav.repository.quote.QuoteRepository;
import com.sales.maidav.repository.user.UserRepository;
import com.sales.maidav.service.settings.CompanySettingsService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional
public class QuoteServiceImpl implements QuoteService {

    private final QuoteRepository quoteRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final CompanySettingsService companySettingsService;
    private final QuoteCalculator quoteCalculator;

    @Override
    public List<Quote> findAll() {
        Long sellerId = currentUserId();
        return sellerId == null ? List.of() : quoteRepository.findVisible(sellerId);
    }

    @Override
    public Quote findById(Long id) {
        Long sellerId = currentUserId();
        if (sellerId == null) {
            throw new RuntimeException("Presupuesto no encontrado");
        }
        Quote quote = quoteRepository.findByIdAndSeller_Id(id, sellerId)
                .or(() -> quoteRepository.findByIdAndPinnedTrue(id))
                .orElseThrow(() -> new RuntimeException("Presupuesto no encontrado"));
        quote.getItems().size();
        quote.getPlanOptions().size();
        return quote;
    }

    @Override
    public Quote create(QuotePriceMode priceMode, List<QuoteItemInput> inputs) {
        return create(priceMode, inputs, null);
    }

    @Override
    public Quote create(QuotePriceMode priceMode, List<QuoteItemInput> inputs, LocalDate expiresOn) {
        if (expiresOn != null && expiresOn.isBefore(LocalDate.now())) {
            throw new InvalidQuoteException("La fecha de vencimiento no puede ser anterior a hoy");
        }
        Quote quote = buildQuote(priceMode, inputs);
        quote.setExpiresOn(expiresOn);
        quoteRepository.save(quote);
        if (quote.getQuoteNumber() == null || quote.getQuoteNumber().isBlank()) {
            quote.setQuoteNumber(formatNumber("P-", quote.getId()));
        }
        return quote;
    }

    private Quote buildQuote(QuotePriceMode priceMode, List<QuoteItemInput> inputs) {
        if (priceMode == null) {
            throw new InvalidQuoteException("Debe seleccionar el tipo de precio");
        }
        if (inputs == null || inputs.isEmpty()) {
            throw new InvalidQuoteException("Debe agregar al menos un producto");
        }

        User seller = currentUser();
        CompanySettings settings = companySettingsService.getSettings();

        List<QuoteItem> items = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;
        BigDecimal financingBaseAmount = BigDecimal.ZERO;
        BigDecimal costAmount = BigDecimal.ZERO;

        for (int index = 0; index < inputs.size(); index++) {
            QuoteItemInput input = inputs.get(index);
            if (input.productId() == null || input.quantity() == null) {
                throw new InvalidQuoteException("Producto y cantidad son obligatorios");
            }
            if (input.quantity() <= 0) {
                throw new InvalidQuoteException("La cantidad debe ser mayor a cero");
            }

            Product product = productRepository.findById(input.productId())
                    .filter(Product::isActive)
                    .orElseThrow(() -> new InvalidQuoteException("Producto no encontrado"));

            BigDecimal unitPrice = QuotePricingSupport.resolveVisibleUnitPrice(product, priceMode);
            BigDecimal financingUnitPrice = QuotePricingSupport.resolveFinancingUnitPrice(product, priceMode);
            BigDecimal lineTotal = unitPrice
                    .multiply(BigDecimal.valueOf(input.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal financingLineTotal = financingUnitPrice
                    .multiply(BigDecimal.valueOf(input.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);

            QuoteItem item = new QuoteItem();
            item.setProduct(product);
            item.setDisplayOrder(index + 1);
            item.setProductCode(product.getProductCode());
            item.setProductDescription(product.getDescription());
            item.setProductImagePath(product.getImagePath());
            item.setQuantity(input.quantity());
            item.setUnitPrice(unitPrice);
            item.setLineTotal(lineTotal);
            items.add(item);

            totalAmount = totalAmount.add(lineTotal);
            financingBaseAmount = financingBaseAmount.add(financingLineTotal);
            costAmount = costAmount.add(QuotePricingSupport.resolveCost(product)
                    .multiply(BigDecimal.valueOf(input.quantity())));
        }

        BigDecimal pricingBaseAmount = totalAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal normalizedFinancingBaseAmount = financingBaseAmount.setScale(2, RoundingMode.HALF_UP);

        Quote quote = new Quote();
        quote.setSeller(seller);
        quote.setPriceMode(priceMode);
        quote.setItemCount(items.size());
        quote.setProductSummary(buildProductSummary(items));
        quote.setPricingBaseAmount(pricingBaseAmount);
        quote.setFinancingBaseAmount(normalizedFinancingBaseAmount);
        quote.setCashAmount(quoteCalculator.calculateCashTotal(normalizedFinancingBaseAmount, settings));
        quote.setDebitAmount(quoteCalculator.calculateDebitTotal(normalizedFinancingBaseAmount, settings));
        quote.setTotalAmount(totalAmount.setScale(2, RoundingMode.HALF_UP));

        for (QuoteItem item : items) {
            quote.addItem(item);
        }

        for (QuotePlanSnapshot snapshot : quoteCalculator.calculatePlanSnapshots(
                normalizedFinancingBaseAmount,
                costAmount.setScale(2, RoundingMode.HALF_UP),
                settings
        )) {
            QuotePlanOption option = new QuotePlanOption();
            option.setDisplayOrder(snapshot.displayOrder());
            option.setPlanType(snapshot.planType());
            option.setTitle(snapshot.title());
            option.setPromoText(snapshot.promoText());
            option.setInstallmentCount(snapshot.installmentCount());
            option.setFeeAmount(snapshot.feeAmount());
            option.setCashFeeAmount(snapshot.cashFeeAmount());
            quote.addPlanOption(option);
        }
        return quote;
    }

    @Override
    public void delete(Long id) {
        Quote quote = findOwned(id);
        quoteRepository.delete(quote);
    }

    @Override
    public void setPinned(Long id, boolean pinned) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))) {
            throw new AccessDeniedException("Solo el administrador puede anclar presupuestos");
        }
        findOwned(id).setPinned(pinned);
    }

    private Quote findOwned(Long id) {
        Long sellerId = currentUserId();
        if (sellerId == null) {
            throw new AccessDeniedException("No se pudo identificar al usuario actual");
        }
        return quoteRepository.findByIdAndSeller_Id(id, sellerId)
                .orElseThrow(() -> new AccessDeniedException("No puede modificar un presupuesto ajeno"));
    }

    @Override
    public String previewNextQuoteNumber() {
        return formatNumber("P-", quoteRepository.nextQuoteId());
    }

    private String buildProductSummary(List<QuoteItem> items) {
        LinkedHashSet<String> descriptions = new LinkedHashSet<>();
        for (QuoteItem item : items) {
            if (item.getProductDescription() != null && !item.getProductDescription().isBlank()) {
                descriptions.add(item.getProductDescription().trim());
            }
        }
        List<String> orderedDescriptions = new ArrayList<>(descriptions);
        if (orderedDescriptions.isEmpty()) {
            return "Sin productos";
        }
        if (orderedDescriptions.size() <= 2) {
            return String.join(", ", orderedDescriptions);
        }
        return orderedDescriptions.get(0) + ", " + orderedDescriptions.get(1) + " +" + (orderedDescriptions.size() - 2);
    }

    private String formatNumber(String prefix, Long id) {
        if (id == null) {
            return null;
        }
        return prefix + String.format("%06d", id);
    }

    private User currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new InvalidQuoteException("No se pudo identificar al vendedor actual");
        }
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new InvalidQuoteException("No se pudo identificar al vendedor actual"));
    }

    private Long currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return null;
        }
        return userRepository.findByEmail(authentication.getName())
                .map(User::getId)
                .orElse(null);
    }
}
