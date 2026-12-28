package com.sales.maidav.web.controller.web;

import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.product.ProductPriceAdjustment;
import com.sales.maidav.model.product.PriceAdjustmentScope;
import com.sales.maidav.model.product.PriceAdjustmentType;
import com.sales.maidav.model.settings.CompanySettings;
import com.sales.maidav.service.client.ClientService;
import com.sales.maidav.service.product.DuplicateProductCodeException;
import com.sales.maidav.service.product.InvalidProductException;
import com.sales.maidav.service.product.MonthlyPriceFilter;
import com.sales.maidav.service.product.MonthlyPricePreview;
import com.sales.maidav.service.product.ProductService;
import com.sales.maidav.service.product.ProviderService;
import com.sales.maidav.service.settings.CompanySettingsService;
import com.sales.maidav.service.export.ExportDocumentService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.beans.PropertyEditorSupport;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Controller
@RequestMapping("/products")
@RequiredArgsConstructor
public class ProductController {

    private static final int PRODUCT_PAGE_SIZE = 15;
    private static final String MONTHLY_PREVIEW_SESSION_ATTRIBUTE = ProductController.class.getName() + ".monthlyPreview";

    private record MonthlyConfirmation(UUID token, MonthlyPricePreview preview) {}

    @InitBinder
    public void initBinder(WebDataBinder binder) {
        // FIX COSTO PRODUCTO
        binder.registerCustomEditor(BigDecimal.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                if (text == null) {
                    setValue(null);
                    return;
                }
                String normalized = text.trim().replace(" ", "");
                if (normalized.isEmpty()) {
                    setValue(null);
                    return;
                }
                normalized = normalized.replace("$", "");
                normalized = normalizeDecimalValue(normalized);
                try {
                    setValue(new BigDecimal(normalized));
                } catch (NumberFormatException ex) {
                    setValue(null);
                }
            }
        });
    }

    private String normalizeDecimalValue(String rawValue) {
        String normalized = rawValue;
        boolean hasComma = normalized.contains(",");
        boolean hasDot = normalized.contains(".");

        if (hasComma && hasDot) {
            if (normalized.lastIndexOf(',') > normalized.lastIndexOf('.')) {
                return normalized.replace(".", "").replace(",", ".");
            }
            return normalized.replace(",", "");
        }

        if (hasComma) {
            int commaIndex = normalized.lastIndexOf(',');
            int decimalDigits = normalized.length() - commaIndex - 1;
            if (decimalDigits == 3 && normalized.indexOf(',') == commaIndex) {
                return normalized.replace(",", "");
            }
            return normalized.replace(".", "").replace(",", ".");
        }

        if (hasDot) {
            int dotIndex = normalized.lastIndexOf('.');
            int decimalDigits = normalized.length() - dotIndex - 1;
            if (decimalDigits == 3 && normalized.indexOf('.') == dotIndex) {
                return normalized.replace(".", "");
            }
        }

        return normalized;
    }

    private final ProductService productService;
    private final ProviderService providerService;
    private final CompanySettingsService companySettingsService;
    private final ClientService clientService;
    private final ExportDocumentService exportDocumentService;
    @Value("${app.upload-dir:uploads}")
    private String uploadDir;

    @GetMapping
    @PreAuthorize("hasAuthority('PRODUCT_READ')")
    public String list(@RequestParam(required = false) Boolean lowStock,
                       @RequestParam(required = false) Boolean includeOutOfStock,
                       @RequestParam(required = false) String q,
                       @RequestParam(required = false) Long providerId,
                       @RequestParam(required = false) String updateAgeFilter,
                       @RequestParam(defaultValue = "0") Integer page,
                       @RequestParam(required = false) Long productId,
                       Model model) {
        int safePage = page == null || page < 0 ? 0 : page;
        boolean showOutOfStock = Boolean.TRUE.equals(includeOutOfStock);
        Page<Product> productsPage = productService.findPageForListing(
                Boolean.TRUE.equals(lowStock),
                showOutOfStock,
                q,
                providerId,
                updateAgeFilter,
                PageRequest.of(
                        safePage,
                        PRODUCT_PAGE_SIZE,
                        Sort.by(Sort.Order.asc("id"))
                )
        );
        if (Boolean.TRUE.equals(lowStock)) {
            model.addAttribute("lowStockOnly", true);
        }
        model.addAttribute("includeOutOfStock", showOutOfStock);
        model.addAttribute("q", q);
        model.addAttribute("providerId", providerId);
        model.addAttribute("updateAgeFilter", updateAgeFilter);
        model.addAttribute("focusProductId", productId);
        return renderListing(productsPage, model);
    }

    @GetMapping("/pending-prices")
    @PreAuthorize("hasAuthority('PRODUCT_READ')")
    public String pendingPrices(@RequestParam(defaultValue = "RETAIL") PriceAdjustmentScope scope,
                                @RequestParam(defaultValue = "ALL") MonthlyPriceFilter.Stock stock,
                                @RequestParam(required = false) String q,
                                @RequestParam(required = false) Long providerId,
                                @RequestParam(defaultValue = "0") int page, Model model) {
        if (scope == PriceAdjustmentScope.ALL) {
            return "redirect:/products/pending-prices";
        }
        MonthlyPriceFilter filter = new MonthlyPriceFilter(scope, stock, q, providerId);
        MonthlyPriceFilter.Period period = MonthlyPriceFilter.Period.current();
        Page<Product> productsPage = productService.findPendingPricePage(filter, period,
                PageRequest.of(Math.max(0, page), PRODUCT_PAGE_SIZE));
        model.addAttribute("monthlyFilter", filter);
        model.addAttribute("monthlyPeriod", period);
        model.addAttribute("q", q);
        model.addAttribute("providerId", providerId);
        return renderListing(productsPage, model);
    }

    private String renderListing(Page<Product> productsPage, Model model) {
        model.addAttribute("products", productsPage.getContent());
        model.addAttribute("productPage", productsPage);
        model.addAttribute("currentPage", productsPage.getNumber());
        model.addAttribute("totalPages", productsPage.getTotalPages());
        model.addAttribute("pageSize", PRODUCT_PAGE_SIZE);
        model.addAttribute("providers", providerService.findAll());
        model.addAttribute("clients", clientService.findAll());
        model.addAttribute("adjustmentTypes", PriceAdjustmentType.values());
        List<ProductPriceAdjustment> adjustments = productService.findRecentAdjustments();
        model.addAttribute("adjustments", adjustments);
        model.addAttribute("adjustmentProductCodes", productService.findAdjustmentProductCodes(
                adjustments.stream().map(ProductPriceAdjustment::getId).toList()
        ));
        model.addAttribute("calculatorConfig", buildCalculatorConfig());
        return "pages/products/index";
    }

    @PostMapping("/pending-prices/preview")
    @PreAuthorize("hasAuthority('PRODUCT_READ') and hasAuthority('PRODUCT_UPDATE')")
    public String previewMonthlyIncrease(@RequestParam PriceAdjustmentScope scope,
                                         @RequestParam MonthlyPriceFilter.Stock stock,
                                         @RequestParam(required = false) String q,
                                         @RequestParam(required = false) Long providerId,
                                         @RequestParam BigDecimal percentage, HttpSession session,
                                         RedirectAttributes redirectAttributes) {
        redirectMonthlyFilters(scope, stock, q, providerId, redirectAttributes);
        session.removeAttribute(MONTHLY_PREVIEW_SESSION_ATTRIBUTE);
        try {
            MonthlyPricePreview preview = productService.previewMonthlyIncrease(
                    new MonthlyPriceFilter(scope, stock, q, providerId), percentage);
            UUID token = UUID.randomUUID();
            session.setAttribute(MONTHLY_PREVIEW_SESSION_ATTRIBUTE, new MonthlyConfirmation(token, preview));
            redirectAttributes.addFlashAttribute("monthlyConfirmationToken", token);
            redirectAttributes.addFlashAttribute("monthlyPreview", preview);
        } catch (InvalidProductException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/products/pending-prices";
    }

    @PostMapping("/pending-prices/confirm")
    @PreAuthorize("hasAuthority('PRODUCT_READ') and hasAuthority('PRODUCT_UPDATE')")
    public String confirmMonthlyIncrease(@RequestParam UUID token, HttpSession session,
                                         RedirectAttributes redirectAttributes) {
        MonthlyConfirmation confirmation = (MonthlyConfirmation) session.getAttribute(MONTHLY_PREVIEW_SESSION_ATTRIBUTE);
        if (confirmation == null || !confirmation.token().equals(token)) {
            redirectAttributes.addFlashAttribute("errorMessage", "La vista previa ya no está disponible. Vuelva a revisar el aumento.");
            return "redirect:/products/pending-prices";
        }
        session.removeAttribute(MONTHLY_PREVIEW_SESSION_ATTRIBUTE);
        MonthlyPricePreview preview = confirmation.preview();
        MonthlyPriceFilter filter = preview.filter();
        redirectMonthlyFilters(filter.scope(), filter.stock(), filter.query(), filter.providerId(), redirectAttributes);
        try {
            long updated = productService.applyMonthlyIncrease(preview);
            long unchanged = preview.productIds().size() - updated;
            String message = "Precios actualizados: " + updated + " producto(s).";
            if (unchanged > 0) {
                message += " Sin cambio después del redondeo: " + unchanged + ".";
            }
            redirectAttributes.addFlashAttribute("successMessage", message);
        } catch (InvalidProductException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/products/pending-prices";
    }

    private void redirectMonthlyFilters(PriceAdjustmentScope scope, MonthlyPriceFilter.Stock stock, String q,
                                        Long providerId, RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("scope", scope.name());
        redirectAttributes.addAttribute("stock", stock.name());
        if (q != null && !q.isBlank()) {
            redirectAttributes.addAttribute("q", q);
        }
        if (providerId != null) {
            redirectAttributes.addAttribute("providerId", providerId);
        }
    }

    @GetMapping("/price-list/export")
    @PreAuthorize("hasAuthority('PRODUCT_READ')")
    public ResponseEntity<byte[]> exportPriceList(@RequestParam ExportDocumentService.PriceListType type,
                                                  @RequestParam ExportDocumentService.ExportFormat format) {
        byte[] document = exportDocumentService.productPrices(
                productService.findAll().stream()
                        .sorted(java.util.Comparator.comparing(Product::getProductCode, java.util.Comparator.nullsLast(String::compareToIgnoreCase)))
                        .toList(),
                type,
                format,
                companySettingsService.getSettings()
        );
        String extension = format == ExportDocumentService.ExportFormat.PDF ? "pdf" : "xlsx";
        String mediaType = format == ExportDocumentService.ExportFormat.PDF ? MediaType.APPLICATION_PDF_VALUE
                : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=lista-precios-" + type.label() + "." + extension)
                .contentType(MediaType.parseMediaType(mediaType))
                .body(document);
    }

    private Map<String, Object> buildCalculatorConfig() {
        CompanySettings settings = companySettingsService.getSettings();
        Map<String, Object> cfg = new HashMap<>();
        cfg.put("recargo", getDecimal(settings.getCalcRecargo(), "1.26"));
        cfg.put("multContado", getDecimal(settings.getCalcMultContado(), "1.30"));
        cfg.put("multDebito", getDecimal(settings.getCalcMultDebito(), "1.50"));
        cfg.put("dias", getInt(settings.getCalcDias(), 144));
        cfg.put("intDia", getDecimal(settings.getCalcIntDia(), "2.00"));
        cfg.put("semanas", getInt(settings.getCalcSemanas(), 13));
        cfg.put("intSem", getDecimal(settings.getCalcIntSem(), "2.00"));
        cfg.put("mesesCorto", getInt(settings.getCalcMesesCorto(), 4));
        cfg.put("intMesCorto", getDecimal(settings.getCalcIntMesCorto(), "2.00"));
        cfg.put("mesesLargo", getInt(settings.getCalcMesesLargo(), 8));
        cfg.put("intMesLargo", getDecimal(settings.getCalcIntMesLargo(), "2.50"));
        cfg.put("monthlyLongMinCost", getAmount(settings.getCalcMonthlyLongMinCost()));
        return cfg;
    }

    private BigDecimal getDecimal(BigDecimal value, String fallback) {
        return value == null ? new BigDecimal(fallback) : value;
    }

    private BigDecimal getAmount(BigDecimal value) {
        return value == null || value.compareTo(BigDecimal.ZERO) <= 0 ? BigDecimal.ZERO : value;
    }

    private Integer getInt(Integer value, int fallback) {
        return value == null || value < 1 ? fallback : value;
    }

    @GetMapping("/new")
    @PreAuthorize("hasAuthority('PRODUCT_CREATE')")
    public String createForm(Model model) {
        Product product = new Product();
        model.addAttribute("product", product);
        model.addAttribute("providers", providerService.findAll());
        return "pages/products/form";
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PRODUCT_CREATE')")
    public String create(Product product,
                         @RequestParam(required = false) MultipartFile image,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        try {
            attachImage(product, image);
            productService.create(product);
            redirectAttributes.addFlashAttribute("successMessage", "Producto guardado correctamente");
            return "redirect:/products";
        } catch (InvalidProductException | DuplicateProductCodeException ex) {
            model.addAttribute("product", product);
            model.addAttribute("formError", ex.getMessage());
            model.addAttribute("providers", providerService.findAll());
            return "pages/products/form";
        }
    }

    @GetMapping("/{id}/edit")
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE')")
    public String editForm(@PathVariable Long id, Model model) {
        Product product = productService.findById(id);
        model.addAttribute("product", product);
        model.addAttribute("providers", providerService.findAll());
        return "pages/products/form";
    }

    @PostMapping("/{id}")
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE')")
    public String update(@PathVariable Long id,
                         Product product,
                         @RequestParam(required = false) MultipartFile image,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        try {
            if (image == null || image.isEmpty()) {
                Product existing = productService.findById(id);
                product.setImagePath(existing.getImagePath());
            } else {
                attachImage(product, image);
            }
            productService.update(id, product);
            redirectAttributes.addFlashAttribute("successMessage", "Producto guardado correctamente");
            return "redirect:/products";
        } catch (InvalidProductException | DuplicateProductCodeException ex) {
            product.setId(id);
            model.addAttribute("product", product);
            model.addAttribute("formError", ex.getMessage());
            model.addAttribute("providers", providerService.findAll());
            return "pages/products/form";
        }
    }

    @PostMapping("/{id}/delete")
    @PreAuthorize("hasAuthority('PRODUCT_DELETE')")
    public String delete(@PathVariable Long id,
                         @RequestParam(name = "reason", required = false) String reason,
                         RedirectAttributes redirectAttributes) {
        try {
            productService.delete(id, reason);
            redirectAttributes.addFlashAttribute("successMessage", "Producto dado de baja correctamente");
        } catch (InvalidProductException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/products";
    }

    @PostMapping("/bulk-increase")
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE')")
    public String bulkIncrease(@RequestParam BigDecimal percentage,
                               @RequestParam(required = false) Long providerId,
                               @RequestParam(defaultValue = "INCREASE") PriceAdjustmentType adjustmentType,
                               @RequestParam(defaultValue = "ALL") PriceAdjustmentScope scope,
                               RedirectAttributes redirectAttributes) {
        try {
            long updated = productService.bulkAdjustPrices(percentage, providerId, adjustmentType, scope);
            redirectAttributes.addFlashAttribute("successMessage", "Precios actualizados: " + updated + " producto(s)");
        } catch (InvalidProductException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        if (providerId != null) {
            return "redirect:/products?providerId=" + providerId;
        }
        return "redirect:/products";
    }

    @PostMapping("/adjustments/{id}/undo")
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE')")
    public String undoAdjustment(@PathVariable Long id,
                                 RedirectAttributes redirectAttributes) {
        try {
            productService.undoAdjustment(id);
            redirectAttributes.addFlashAttribute("successMessage", "Ajuste deshecho correctamente");
        } catch (InvalidProductException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/products";
    }

    @GetMapping("/barcode/generate")
    @ResponseBody
    @PreAuthorize("hasAuthority('PRODUCT_UPDATE') or hasAuthority('PRODUCT_CREATE')")
    public Map<String, String> generateBarcode() {
        return Map.of("barcode", productService.generateSystemBarcode());
    }

    @GetMapping("/barcode/lookup")
    @ResponseBody
    @PreAuthorize("hasAuthority('PRODUCT_READ')")
    public Map<String, Object> lookupBarcode(@RequestParam String barcode) {
        Product product = productService.findByBarcode(barcode);
        return Map.of(
                "productId", product.getId(),
                "barcode", product.getBarcode(),
                "productCode", product.getProductCode(),
                "description", product.getDescription(),
                "imagePath", Objects.toString(product.getImagePath(), ""),
                "stockAvailable", product.getStockAvailable(),
                "priceRetail", product.getPriceRetail(),
                "costAmount", resolveProductCost(product),
                "baseAmount", resolveFinancingBase(product)
        );
    }

    private BigDecimal resolveProductCost(Product product) {
        if (product.getCost() == null) {
            return BigDecimal.ZERO;
        }
        return product.getCost().setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal resolveFinancingBase(Product product) {
        if (product.getCost() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal vatMultiplier = BigDecimal.ONE.add(
                product.getVatRate() == null
                        ? BigDecimal.ZERO
                        : product.getVatRate().divide(new BigDecimal("100"), 4, RoundingMode.HALF_UP)
        );
        return product.getCost()
                .multiply(vatMultiplier)
                .setScale(2, RoundingMode.HALF_UP);
    }

    // RESTRICCION POR ROL
    @GetMapping(value = "/barcode/label", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('PRODUCT_BARCODE_LABEL')")
    public String barcodeLabel(@RequestParam String barcode,
                               @RequestParam(required = false) String description,
                               @RequestParam(required = false) String productCode,
                               Model model) {
        model.addAttribute("barcode", barcode);
        model.addAttribute("description", description);
        model.addAttribute("productCode", productCode);
        model.addAttribute("barcodeSvg", productService.renderBarcodeLabelSvg(barcode));
        return "pages/products/barcode-label";
    }

    @GetMapping(value = "/barcode/sheet", produces = MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('PRODUCT_BARCODE_SHEET')")
    public String barcodeSheet(@RequestParam String barcode,
                               @RequestParam(required = false) String description,
                               @RequestParam(required = false) String productCode,
                               @RequestParam(defaultValue = "12") Integer copies,
                               Model model) {
        int safeCopies = copies == null ? 12 : Math.max(1, Math.min(copies, 65));
        List<Integer> labels = java.util.stream.IntStream.range(0, safeCopies).boxed().toList();
        model.addAttribute("barcode", barcode);
        model.addAttribute("description", description);
        model.addAttribute("productCode", productCode);
        model.addAttribute("copies", safeCopies);
        model.addAttribute("labels", labels);
        model.addAttribute("barcodeSvg", productService.renderBarcodeLabelSvg(barcode));
        return "pages/products/barcode-sheet";
    }

    private void attachImage(Product product, MultipartFile image) {
        if (image == null || image.isEmpty()) {
            return;
        }
        String fileName = UUID.randomUUID() + "-" + image.getOriginalFilename();
        Path productUploadDir = Paths.get(uploadDir, "products");
        Path target = productUploadDir.resolve(fileName);
        try {
            Files.createDirectories(productUploadDir);
            Files.write(target, image.getBytes());
            product.setImagePath("/uploads/products/" + fileName);
        } catch (IOException e) {
            throw new InvalidProductException("No se pudo guardar la imagen");
        }
    }
}

