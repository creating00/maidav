package com.sales.maidav.web.controller.web;

import com.sales.maidav.model.product.Product;
import com.sales.maidav.model.sale.SaleItem;
import com.sales.maidav.model.product.ProductPriceAdjustmentItem;
import com.sales.maidav.repository.product.ProductRepository;
import com.sales.maidav.repository.product.ProductPriceAdjustmentRepository;
import com.sales.maidav.repository.product.ProductPriceAdjustmentItemRepository;
import com.sales.maidav.service.product.InvalidProductException;
import com.sales.maidav.service.product.ProductServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ProductDeletionTest {
    private ProductRepository products;
    private ProductServiceImpl service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        products = mock(ProductRepository.class);
        service = new ProductServiceImpl(products, mock(ProductPriceAdjustmentRepository.class),
                mock(ProductPriceAdjustmentItemRepository.class));
        mvc = MockMvcBuilders.standaloneSetup(new ProductController(service, null, null, null, null)).build();
    }

    @Test
    void deletionPreservesProductAndHistoricalReferences() throws Exception {
        Product product = new Product();
        product.setId(531L);
        product.setStockAvailable(8);
        product.setProductCode("P-531");
        product.setImagePath("/uploads/products/531.jpg");
        SaleItem saleItem = new SaleItem();
        saleItem.setProduct(product);
        ProductPriceAdjustmentItem priceItem = new ProductPriceAdjustmentItem();
        priceItem.setProduct(product);
        when(products.findByIdForUpdate(531L)).thenReturn(Optional.of(product));

        mvc.perform(post("/products/531/delete").param("reason", "  Fuera de línea  "))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/products"))
                .andExpect(flash().attribute("successMessage", "Producto dado de baja correctamente"));

        assertThat(product.isActive()).isFalse();
        assertThat(product.getDeletionReason()).isEqualTo("Fuera de línea");
        assertThat(saleItem.getProduct()).isSameAs(product);
        assertThat(priceItem.getProduct()).isSameAs(product);
        assertThat(product.getStockAvailable()).isEqualTo(8);
        assertThat(product.getProductCode()).isEqualTo("P-531");
        assertThat(product.getImagePath()).isEqualTo("/uploads/products/531.jpg");
        verify(products, never()).deleteById(anyLong());
        verify(products, never()).delete(any(Product.class));
    }

    @Test
    void missingProductReturnsMessage() throws Exception {
        mvc.perform(post("/products/531/delete").param("reason", "Fuera de línea"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/products"))
                .andExpect(flash().attribute("errorMessage", "Producto no encontrado"));
    }

    @Test
    void deletionRequiresReason() throws Exception {
        mvc.perform(post("/products/531/delete"))
                .andExpect(redirectedUrl("/products"))
                .andExpect(flash().attribute("errorMessage", "Ingresá el motivo de la baja."));
        mvc.perform(post("/products/531/delete").param("reason", "   "))
                .andExpect(redirectedUrl("/products"))
                .andExpect(flash().attribute("errorMessage", "Ingresá el motivo de la baja."));
        mvc.perform(post("/products/531/delete").param("reason", "a".repeat(501)))
                .andExpect(redirectedUrl("/products"))
                .andExpect(flash().attribute("errorMessage", "El motivo de la baja admite hasta 500 caracteres."));
        verifyNoInteractions(products);
    }

    @Test
    void repeatedDeletionIsHarmless() {
        Product product = new Product();
        product.setActive(false);
        product.setDeletionReason("Motivo original");
        when(products.findByIdForUpdate(531L)).thenReturn(Optional.of(product));
        service.delete(531L, "Segundo motivo");
        assertThat(product.isActive()).isFalse();
        assertThat(product.getDeletionReason()).isEqualTo("Motivo original");
        verify(products, never()).deleteById(anyLong());
    }

    @Test
    void historyNoticeShowsEscapedReasonInRedOnlyAfterDeletion() {
        var resolver = new org.thymeleaf.templateresolver.ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var engine = new org.thymeleaf.spring6.SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        var context = new org.thymeleaf.context.Context();
        Product product = new Product();
        context.setVariable("product", product);

        assertThat(engine.process("fragments/product-deletion", context)).doesNotContain("text-red-700");
        product.setActive(false);
        assertThat(engine.process("fragments/product-deletion", context)).contains("Producto dado de baja");
        product.setDeletionReason("Fuera de línea <oferta>");
        assertThat(engine.process("fragments/product-deletion", context))
                .contains("text-red-700", "Motivo de la baja: Fuera de línea &lt;oferta&gt;");
    }

    @Test
    void inactiveProductCannotBeLookedUpOrEdited() {
        Product product = new Product();
        product.setActive(false);
        when(products.findById(531L)).thenReturn(Optional.of(product));
        when(products.findByBarcode("7791234567890")).thenReturn(Optional.of(product));
        assertThatThrownBy(() -> service.findById(531L)).isInstanceOf(InvalidProductException.class);
        assertThatThrownBy(() -> service.update(531L, new Product())).isInstanceOf(InvalidProductException.class);
        assertThatThrownBy(() -> service.findByBarcode("7791234567890"))
                .isInstanceOf(InvalidProductException.class);
    }

    @Test
    void catalogAndCountUseActiveProducts() {
        Product active = new Product();
        when(products.findAllByActiveTrue()).thenReturn(List.of(active));
        when(products.countByActiveTrue()).thenReturn(1L);
        assertThat(service.findAll()).containsExactly(active);
        assertThat(service.count()).isEqualTo(1L);
        verify(products, never()).findAll();
    }
    @Test
    void editFormRendersInactiveProductOnlyInItsHistoricalRow() throws Exception {
        String form = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/templates/pages/sales/form.html"));
        int start = form.indexOf("<select name=\"productIds\"");
        String select = form.substring(start, form.indexOf("</select>", start) + "</select>".length());
        Product product = new Product();
        product.setId(531L);
        product.setActive(false);
        product.setProductCode("P-531");
        product.setDescription("Historico");
        product.setCost(java.math.BigDecimal.TEN);
        product.setVatRate(java.math.BigDecimal.ZERO);
        SaleItem item = new SaleItem();
        item.setProduct(product);
        item.setQuantity(3);
        var engine = new org.thymeleaf.spring6.SpringTemplateEngine();
        engine.setTemplateResolver(new org.thymeleaf.templateresolver.StringTemplateResolver());
        var context = new org.thymeleaf.context.Context();
        context.setVariable("products", List.of());
        context.setVariable("item", item);
        String html = engine.process(select, context);
        assertThat(html).contains("value=\"531\"", "selected", "hidden", "(Inactivo)");
        item.setProduct(new Product());
        assertThat(engine.process(select, context)).doesNotContain("value=\"531\"", "(Inactivo)");
    }
}
