package com.sales.maidav.service.campaign;

import com.sales.maidav.model.campaign.*;
import com.sales.maidav.repository.campaign.*;
import com.sales.maidav.repository.product.ProductRepository;
import com.sales.maidav.repository.user.UserRepository;
import com.sales.maidav.web.dto.CampaignForm;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.*;
import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CampaignServiceImpl implements CampaignService {
    private static final BigDecimal MAX_PRICE = new BigDecimal("9999999999.99");
    private final CampaignRepository repository;
    private final CampaignItemRepository itemRepository;
    private final CampaignIdempotencyKeyRepository keyRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final com.sales.maidav.service.settings.CompanySettingsService settingsService;

    @Override
    @Transactional
    public Campaign create(CampaignForm form, Long userId) {
        String key;
        try {
            if (userId == null || form.getOperationKey() == null || form.getOperationKey().length() != 36) throw new IllegalArgumentException();
            key = UUID.fromString(form.getOperationKey()).toString();
        } catch (IllegalArgumentException ex) { throw new InvalidCampaignException("Abra un formulario nuevo para registrar la campaña"); }
        keyRepository.insertIfAbsent(userId, key);
        var request = keyRepository.findForUpdate(userId, key).orElseThrow();
        if (request.getCampaign() != null) return request.getCampaign();
        if (form.getName() == null || form.getName().isBlank() || form.getName().length() > 150) throw new InvalidCampaignException("Ingrese un nombre de hasta 150 caracteres");
        if (form.getDescription() != null && form.getDescription().length() > 2000) throw new InvalidCampaignException("La descripción admite hasta 2000 caracteres");
        if (form.getStartDate() == null || form.getEndDate() == null || form.getStartDate().getYear() < 1 || form.getEndDate().getYear() > 9999 || form.getEndDate().isBefore(form.getStartDate())) throw new InvalidCampaignException("Ingrese fechas válidas: fin no puede ser anterior a inicio");
        if (form.getItems() == null || form.getItems().isEmpty() || form.getItems().size() > 100) throw new InvalidCampaignException("Agregue entre 1 y 100 productos");
        Campaign campaign = new Campaign();
        campaign.setName(form.getName().trim());
        campaign.setDescription(form.getDescription() == null ? null : form.getDescription().trim());
        campaign.setStartDate(form.getStartDate());
        campaign.setEndDate(form.getEndDate());
        campaign.setRegisteredBy(userRepository.findById(userId).orElseThrow(() -> new InvalidCampaignException("Usuario no encontrado")));
        Set<Long> seen = new HashSet<>();
        for (CampaignForm.Item input : form.getItems()) {
            if (input == null || input.getProductId() == null || input.getDiscountMode() == null || !seen.add(input.getProductId())) throw new InvalidCampaignException("Seleccione productos sin repetir y el tipo de oferta");
            var product = productRepository.findById(input.getProductId()).filter(candidate -> candidate.isActive()).orElseThrow(() -> new InvalidCampaignException("Producto no encontrado"));
            BigDecimal normal = product.getPriceRetail();
            validatePrice(normal);
            BigDecimal value = input.getDiscountValue();
            if (!input.isPlanned()) validatePrice(value);
            BigDecimal offer;
            if (input.isPlanned()) {
                offer = BigDecimal.ONE; // Replaced by the persisted cash plan below.
            } else if (input.getDiscountMode() == DiscountMode.PERCENTAGE) {
                if (value.compareTo(new BigDecimal("100")) >= 0) throw new InvalidCampaignException("El descuento debe ser mayor a 0 y menor a 100%");
                offer = normal.multiply(BigDecimal.ONE.subtract(value.movePointLeft(2))).setScale(2, RoundingMode.HALF_UP);
            } else offer = value.setScale(2);
            if (!input.isPlanned() && (offer.signum() <= 0 || offer.compareTo(normal) >= 0)) throw new InvalidCampaignException("El precio de oferta debe ser positivo y menor al precio minorista normal");
            CampaignItem item = new CampaignItem();
            item.setCampaign(campaign);
            item.setProduct(product);
            item.setProductCode(product.getProductCode());
            item.setProductDescription(product.getDescription());
            item.setImagePath(product.getImagePath());
            item.setNormalPrice(normal.setScale(2));
            item.setOfferPrice(offer);
            item.setDiscountMode(input.getDiscountMode());
            item.setDiscountValue(input.isPlanned() ? BigDecimal.ONE : value.setScale(2));
            if (input.isPlanned()) createPlans(item, input);
            campaign.getItems().add(item);
        }
        campaign.setItemCount(campaign.getItems().size());
        repository.save(campaign);
        request.setCampaign(campaign);
        return campaign;
    }

    @Override
    public Campaign findById(Long id) {
        Campaign campaign = repository.findDetail(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaña no encontrada"));
        campaign.getItems().forEach(item -> item.getPlans().size());
        return campaign;
    }

    @Override
    public Page<Campaign> findPage(CampaignFilter state, int page) {
        LocalDate today = LocalDate.now();
        return repository.findAll((root, query, cb) -> switch (state == null ? CampaignFilter.ACTIVE : state) {
            case ALL -> cb.conjunction();
            case CANCELLED -> cb.isTrue(root.get("cancelled"));
            case ACTIVE -> cb.and(cb.isFalse(root.get("cancelled")), cb.lessThanOrEqualTo(root.get("startDate"), today), cb.greaterThanOrEqualTo(root.get("endDate"), today));
            case FUTURE -> cb.and(cb.isFalse(root.get("cancelled")), cb.greaterThan(root.get("startDate"), today));
            case EXPIRED -> cb.and(cb.isFalse(root.get("cancelled")), cb.lessThan(root.get("endDate"), today));
        }, PageRequest.of(Math.max(0, page), 20, Sort.by(Sort.Direction.DESC, "startDate", "id")));
    }

    @Override
    public CampaignOffer findActiveOffer(Long itemId) { return activeOffer(itemId, false); }

    @Override
    public CampaignOffer findOffer(Long itemId) {
        var item = itemRepository.findById(itemId).orElseThrow(() -> new InvalidCampaignException("Oferta no encontrada"));
        if (item.getProduct() == null) throw new InvalidCampaignException("El producto ya no está disponible");
        return new CampaignOffer(item);
    }

    @Override
    @Transactional
    public CampaignOffer lockActiveOffer(Long itemId) { return activeOffer(itemId, true); }

    private CampaignOffer activeOffer(Long itemId, boolean lock) {
        CampaignItem item = itemRepository.findById(itemId).orElseThrow(() -> new InvalidCampaignException("Oferta no encontrada"));
        Campaign campaign = lock ? repository.lockForSale(item.getCampaign().getId()).orElseThrow() : item.getCampaign();
        if (campaign.getState() != CampaignFilter.ACTIVE) throw new InvalidCampaignException("La campaña no está activa. Consulte las ofertas disponibles");
        if (item.getProduct() == null || !item.getProduct().isActive()) throw new InvalidCampaignException("El producto ya no está disponible");
        return new CampaignOffer(item);
    }

    @Override
    public List<CampaignOffer> findActiveHighlights() {
        return itemRepository.findActive(LocalDate.now(), PageRequest.of(0, 3)).stream().map(CampaignOffer::new).toList();
    }

    @Override
    @Transactional
    public void cancel(Long id, Long userId) {
        Campaign campaign = repository.lockForCancellation(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaña no encontrada"));
        if (campaign.isCancelled()) return;
        campaign.setCancelled(true);
        campaign.setCancelledAt(LocalDateTime.now());
        campaign.setCancelledBy(userRepository.findById(userId).orElseThrow(() -> new InvalidCampaignException("Usuario no encontrado")));
    }

    private void validatePrice(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_PRICE) > 0 || value.stripTrailingZeros().scale() > 2) throw new InvalidCampaignException("Ingrese importes positivos con hasta dos decimales y hasta $" + MAX_PRICE);
    }

    private void createPlans(CampaignItem item, CampaignForm.Item input) {
        if (input.getPlans() == null || input.getPlans().isEmpty() || input.getPlans().size() > 20) {
            throw new InvalidCampaignException("Agregue entre 1 y 20 planes por producto, incluyendo un pago único");
        }
        BigDecimal base = input.getSimulationBase();
        validatePrice(base);
        var product = item.getProduct();
        BigDecimal realBase = product.getCost().multiply(BigDecimal.ONE.add(product.getVatRate().movePointLeft(2)));
        var references = referencePlans();
        int cashPlans = 0;
        for (var row : input.getPlans()) {
            if (row == null || row.getName() == null || row.getName().isBlank() || row.getName().length() > 100
                    || row.getInstallmentCount() == null || row.getFrequency() == com.sales.maidav.model.sale.PaymentFrequency.BIWEEKLY || (row.getFrequency() == null && row.getInstallmentCount() != 1)) {
                throw new InvalidCampaignException("Revise nombre, frecuencia y cuotas de cada plan");
            }
            CampaignPlan plan = new CampaignPlan();
            plan.setItem(item);
            plan.setName(row.getName().trim());
            plan.setFrequency(row.getFrequency());
            plan.setInstallmentCount(row.getInstallmentCount());
            plan.setMultiplier(row.getMultiplier());
            plan.setCashInstallment(CampaignPricing.cashFee(base, row.getMultiplier(), row.getInstallmentCount()));
            plan.setTransferInstallment(CampaignPricing.transferFee(plan.getCashInstallment()));
            if (row.getReference() != null && !row.getReference().isBlank()) {
                var reference = references.stream().filter(r -> r.key().equals(row.getReference())).findFirst()
                        .orElseThrow(() -> new InvalidCampaignException("Plan normal de referencia inválido"));
                plan.setNormalCashInstallment(reference.cashFee(realBase));
                plan.setNormalTransferInstallment(reference.transferFee(realBase));
                validatePrice(plan.getNormalCashInstallment());
                validatePrice(plan.getNormalTransferInstallment());
                plan.setNormalInstallmentCount(reference.count());
            }
            if (row.getFrequency() == null) {
                cashPlans++;
                item.setOfferPrice(plan.getCashInstallment());
            }
            item.getPlans().add(plan);
        }
        if (cashPlans != 1) throw new InvalidCampaignException("Incluya exactamente un plan de pago único por producto");
        item.setSimulationBase(base.setScale(2));
        item.setReferenceBase(realBase.setScale(2, RoundingMode.HALF_UP));
        item.setDiscountMode(DiscountMode.FIXED_PRICE);
        item.setDiscountValue(item.getOfferPrice());
    }

    @Override
    public List<CampaignReferencePlan> referencePlans() {
        var settings = settingsService.getSettings();
        BigDecimal surcharge = positive(settings.getCalcRecargo(), "1.26");
        BigDecimal debit = positive(settings.getCalcMultDebito(), "1.50");
        return List.of(
            new CampaignReferencePlan("CASH", "Contado", null, 1, positive(settings.getCalcMultContado(), "1.30"), surcharge, debit),
            new CampaignReferencePlan("DAILY", "Plan diario", com.sales.maidav.model.sale.PaymentFrequency.DAILY, count(settings.getCalcDias(), 144), positive(settings.getCalcIntDia(), "2"), surcharge, debit),
            new CampaignReferencePlan("WEEKLY", "Plan semanal", com.sales.maidav.model.sale.PaymentFrequency.WEEKLY, count(settings.getCalcSemanas(), 13), positive(settings.getCalcIntSem(), "2"), surcharge, debit),
            new CampaignReferencePlan("SHORT", "Plan mensual corto", com.sales.maidav.model.sale.PaymentFrequency.MONTHLY, count(settings.getCalcMesesCorto(), 4), positive(settings.getCalcIntMesCorto(), "2"), surcharge, debit),
            new CampaignReferencePlan("LONG", "Plan mensual largo", com.sales.maidav.model.sale.PaymentFrequency.MONTHLY, count(settings.getCalcMesesLargo(), 8), positive(settings.getCalcIntMesLargo(), "2.5"), surcharge, debit));
    }
    private BigDecimal positive(BigDecimal value, String fallback) { return value == null || value.signum() <= 0 ? new BigDecimal(fallback) : value; }
    private int count(Integer value, int fallback) { return value == null || value < 1 ? fallback : Math.min(365, value); }
}
