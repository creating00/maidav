package com.sales.maidav.service.product;

import com.sales.maidav.model.product.PriceAdjustmentScope;
import com.sales.maidav.service.user.UserDetailsServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "MAIDAV_MONTHLY_PRICE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/maidav_monthly_price_test")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("purchases-test")
@Transactional
class MonthlyPriceIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("MAIDAV_MONTHLY_PRICE_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("MAIDAV_MONTHLY_PRICE_TEST_USER"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("MAIDAV_MONTHLY_PRICE_TEST_PASSWORD", ""));
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProductService products;
    @MockitoBean UserDetailsServiceImpl userDetails;
    @MockitoBean(name = "auditingDateTimeProvider") DateTimeProvider auditingDates;

    @Test
    void previewsAndIncreasesOnlyPendingInStockRetailPricesAcrossPages() throws Exception {
        MonthlyPriceFilter.Period period = MonthlyPriceFilter.Period.forDay(LocalDate.of(2028, 2, 29));
        LocalDateTime beforePeriod = period.firstDay().minusDays(1).atStartOfDay();
        long provider = jdbc.queryForObject("insert into providers(name,created_at) values ('Proveedor de prueba',now()) returning id", Long.class);
        long noStock = product(provider, 0, beforePeriod);
        long initialPrice = product(provider, 1, period.firstDay().atStartOfDay());
        long pending = product(provider, 1, beforePeriod);
        long updatedRetail = product(provider, 1, beforePeriod);
        for (int index = 0; index < 15; index++) {
            product(provider, 1, beforePeriod);
        }
        jdbc.update("update products set updated_at=? where id=?", period.lastDay().atStartOfDay(), pending);
        long retailAdjustment = adjustment("RETAIL", period.lastDay().atTime(23, 59), updatedRetail);
        adjustment("WHOLESALE", period.firstDay().atStartOfDay(), pending);
        jdbc.update("update product_price_adjustments set undone=true where id=?", adjustment("RETAIL", period.firstDay().atStartOfDay(), pending));
        adjustment("RETAIL", period.lastDay().plusDays(1).atStartOfDay(), pending);

        var editorDetails = User.withUsername("price-editor").password("unused")
                .authorities(new SimpleGrantedAuthority("PRODUCT_READ"), new SimpleGrantedAuthority("PRODUCT_UPDATE")).build();
        var readerDetails = User.withUsername("price-reader").password("unused").authorities("PRODUCT_READ").build();
        when(userDetails.loadUserByUsername("price-editor")).thenReturn(editorDetails);
        when(userDetails.loadUserByUsername("price-reader")).thenReturn(readerDetails);
        when(auditingDates.getNow()).thenReturn(Optional.of(period.lastDay().atTime(12, 0)));
        var editor = user(editorDetails);
        var reader = user(readerDetails);
        try (var today = mockStatic(MonthlyPriceFilter.Period.class)) {
            today.when(MonthlyPriceFilter.Period::current).thenReturn(period);

            mvc.perform(get("/products/pending-prices").with(editor).param("providerId", Long.toString(provider))
                            .param("stock", "IN_STOCK").param("q", "Cafe").param("page", "1"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("Productos pendientes: 16")))
                    .andExpect(content().string(containsString("29/02/2028")));

            var scope = PriceAdjustmentScope.WHOLESALE;
            var wholesale = new MonthlyPriceFilter(scope, MonthlyPriceFilter.Stock.IN_STOCK, null, provider);
            assertThat(products.previewMonthlyIncrease(wholesale, BigDecimal.TEN).productIds())
                    .contains(updatedRetail).doesNotContain(pending, initialPrice, noStock);

            mvc.perform(post("/products/pending-prices/preview").with(reader).with(csrf())
                            .param("scope", "RETAIL").param("stock", "IN_STOCK").param("percentage", "15"))
                    .andExpect(status().isForbidden());

            var preview = mvc.perform(post("/products/pending-prices/preview").with(editor).with(csrf())
                            .param("scope", "RETAIL").param("stock", "IN_STOCK")
                            .param("providerId", Long.toString(provider)).param("q", "Cafe").param("percentage", "15"))
                    .andExpect(status().is3xxRedirection()).andReturn();
            String token = preview.getFlashMap().get("monthlyConfirmationToken").toString();
            var session = (MockHttpSession) preview.getRequest().getSession(false);
            mvc.perform(get("/products/pending-prices").with(editor).session(session)
                            .flashAttrs(preview.getFlashMap()).param("stock", "IN_STOCK").param("providerId", Long.toString(provider)))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("de 16 producto(s)")));

            mvc.perform(post("/products/pending-prices/confirm").with(editor).with(csrf()).session(session).param("token", token))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("successMessage", containsString("16 producto(s)")));
            mvc.perform(post("/products/pending-prices/confirm").with(editor).with(csrf()).session(session).param("token", token))
                    .andExpect(flash().attributeExists("errorMessage"));
            var retail = new MonthlyPriceFilter(PriceAdjustmentScope.RETAIL, MonthlyPriceFilter.Stock.IN_STOCK, null, provider);
            assertThat(products.findPendingPricePage(retail, period, PageRequest.of(0, 15))).isEmpty();
            var outOfStock = new MonthlyPriceFilter(PriceAdjustmentScope.RETAIL, MonthlyPriceFilter.Stock.OUT_OF_STOCK, null, provider);
            MonthlyPricePreview stalePreview = products.previewMonthlyIncrease(outOfStock, BigDecimal.TEN);
            assertThat(stalePreview.productIds()).containsExactly(noStock);
            jdbc.update("update products set stock_available=1 where id=?", noStock);
            assertThatThrownBy(() -> products.applyMonthlyIncrease(stalePreview))
                    .isInstanceOf(InvalidProductException.class).hasMessageContaining("Cambió el listado");
        }
        for (long excluded : new long[]{noStock, initialPrice, updatedRetail}) {
            assertThat(retailPrice(excluded)).isEqualByComparingTo("40");
        }
        assertThat(retailPrice(pending)).isEqualByComparingTo("46");
        assertThat(jdbc.queryForObject("select price_wholesale_net from products where id=?", BigDecimal.class, pending))
                .isEqualByComparingTo("30");
        assertThat(jdbc.queryForObject("select undone from product_price_adjustments where id=?", Boolean.class, retailAdjustment)).isFalse();
    }

    private long product(long provider, int stock, LocalDateTime createdAt) {
        return jdbc.queryForObject("""
                insert into products(provider_id, product_code, description, cost, price_wholesale_net, price_retail_net,
                     vat_rate, price_wholesale, price_retail, stock_available, stock_min, stock_max, created_at)
                values (?, ?, 'Café en grano', 20, 30, 40, 0, 30, 40, ?, 0, 100, ?) returning id
                """, Long.class, provider, UUID.randomUUID().toString(), stock, createdAt);
    }

    private long adjustment(String scope, LocalDateTime when, long product) {
        long adjustment = jdbc.queryForObject("""
                insert into product_price_adjustments(adjustment_type, scope, percentage, factor_applied,
                    products_affected, created_by, created_at)
                values ('INCREASE', ?, 15, 1.15, 1, 'test-user', ?) returning id
                """, Long.class, scope, when);
        jdbc.update("insert into product_price_adjustment_items(adjustment_id, product_id) values (?, ?)", adjustment, product);
        return adjustment;
    }

    private BigDecimal retailPrice(long id) {
        return jdbc.queryForObject("select price_retail_net from products where id=?", BigDecimal.class, id);
    }
}
