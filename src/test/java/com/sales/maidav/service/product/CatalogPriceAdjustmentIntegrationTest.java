package com.sales.maidav.service.product;

import com.sales.maidav.service.user.UserDetailsServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static com.sales.maidav.config.ArgentinaTimeZoneConfig.ARGENTINA_ZONE_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "MAIDAV_MONTHLY_PRICE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/maidav_monthly_price_test")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("purchases-test")
@Transactional
class CatalogPriceAdjustmentIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("MAIDAV_MONTHLY_PRICE_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("MAIDAV_MONTHLY_PRICE_TEST_USER"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("MAIDAV_MONTHLY_PRICE_TEST_PASSWORD", ""));
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired UserDetailsServiceImpl userDetailsService;
    private Long provider;
    private String admin;

    @BeforeEach
    void fixtures() {
        provider = jdbc.queryForObject("insert into providers(name,created_at) values ('Proveedor de prueba',now()) returning id", Long.class);
        admin = makeUser("ADMIN");
    }

    @Test
    void showsDatesOnlyForVerifiedChangesToTheDisplayedPriceOfEachList() throws Exception {
        long id = product("Precio con historial", "1020", 2, 90);
        LocalDate today = LocalDate.now(ARGENTINA_ZONE_ID);
        long retailChange = priceEvent(id, "MANUAL", today.minusDays(40));
        jdbc.update("""
                update product_price_adjustment_items
                set previous_price_retail = 1000, new_price_retail = 1020
                where adjustment_id = ?
                """, retailChange);

        long costAndNetChange = priceEvent(id, "MANUAL", today.minusDays(2));
        jdbc.update("""
                update product_price_adjustment_items
                set previous_cost = 10, new_cost = 20,
                    previous_price_retail_net = 842.97, new_price_retail_net = 842.98,
                    previous_price_retail = 1020, new_price_retail = 1020
                where adjustment_id = ?
                """, costAndNetChange);
        priceEvent(id, "INCREASE", today.minusDays(1));

        var response = listing("ALL").andExpect(status().isOk())
                .andExpect(content().string(containsString("Sin cambios registrados")))
                .andReturn();
        var dates = (Map<?, ?>) response.getModelAndView().getModel().get("priceDates");
        var row = (CatalogPriceRow) dates.get(id);
        assertThat(row.retailDate()).isEqualTo(today.minusDays(40));
        assertThat(row.wholesaleDate()).isNull();
    }

    @Test
    void filtersByInclusiveAgeAndStoresExactlyTheReviewedGrossForTheCheckedProduct() throws Exception {
        long checked = product("Objetivo café", "1020", 2, 30);
        long unchecked = product("Producto visible", "1020", 2, 30);
        product("Producto reciente", "1020", 2, 29);
        product("Producto agotado", "1020", 0, 90);
        listing("RETAIL").andExpect(status().isOk()).andExpect(content().string(containsString("Objetivo café")))
                .andExpect(content().string(containsString("Producto visible")))
                .andExpect(content().string(not(containsString("Producto reciente"))))
                .andExpect(content().string(not(containsString("Producto agotado"))));

        MvcResult reviewed = preview(checked, "INCREASE", "15", "RETAIL");
        assertThat(price(checked)).isEqualByComparingTo("1020");
        mvc.perform(get("/products").with(adminLogin()).flashAttrs(reviewed.getFlashMap())
                        .param("providerId", provider.toString()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("$ 1.200,00")));
        confirm(reviewed).andExpect(flash().attribute("successMessage", containsString("1 producto")));
        assertThat(price(checked)).isEqualByComparingTo("1200");
        assertThat(price(unchecked)).isEqualByComparingTo("1020");
        assertThat(amount("price_wholesale", checked)).isEqualByComparingTo("500");
        assertThat(amount("cost", checked)).isEqualByComparingTo("20");
        listing("RETAIL").andExpect(content().string(not(containsString("Objetivo café"))));
        listing("ALL").andExpect(content().string(containsString("Objetivo café")));
        confirm(reviewed).andExpect(flash().attributeExists("errorMessage"));
    }

    @Test
    void adjustsSelectionsFromDifferentPagesAndRejectsProductsOutsideTheFilter() throws Exception {
        long firstPage = product("Primera página", "1021", 1, 30);
        for (int index = 0; index < 14; index++) product("Otro producto " + index, "1021", 1, 30);
        long secondPage = product("Página siguiente", "1021", 1, 30);
        long excluded = product("Sin stock", "1021", 0, 30);
        assertThat(preview(excluded, "INCREASE", "15", "RETAIL").getFlashMap().get("errorMessage")).isNotNull();

        MvcResult reviewed = preview("INCREASE", "15", "RETAIL", firstPage, secondPage);
        var adjustment = (PriceAdjustmentPreview) reviewed.getFlashMap().get("pricePreview");
        assertThat(adjustment.rows()).extracting(PriceAdjustmentPreview.Row::productId).containsExactly(firstPage, secondPage);
        confirm(reviewed).andExpect(flash().attribute("successMessage", containsString("2 producto")))
                .andExpect(flash().attribute("clearPriceSelection", true));
        assertThat(price(firstPage)).isEqualByComparingTo("1200");
        assertThat(price(secondPage)).isEqualByComparingTo("1200");
        assertThat(price(excluded)).isEqualByComparingTo("1021");
    }

    @Test
    void skipsADiscountThatWouldIncreaseThePrice() throws Exception {
        long discount = product("Descuento pequeño", "1021", 1, 30);
        MvcResult reviewed = preview(discount, "DISCOUNT", "1", "RETAIL");
        assertThat(((PriceAdjustmentPreview) reviewed.getFlashMap().get("pricePreview")).hasChanges()).isFalse();
        confirm(reviewed).andExpect(flash().attributeExists("errorMessage"));
        assertThat(price(discount)).isEqualByComparingTo("1021");
    }

    @Test
    void appliesBothListsAndRejectsAStalePreview() throws Exception {
        long id = product("Ambas listas", "1000", 1, 30);
        MvcResult stale = preview(id, "DISCOUNT", "15", "ALL");
        jdbc.update("update products set price_retail=1100 where id=?", id);
        confirm(stale).andExpect(flash().attribute("errorMessage", containsString("Cambió")));
        assertThat(price(id)).isEqualByComparingTo("1100");
        confirm(preview(id, "DISCOUNT", "15", "ALL"))
                .andExpect(flash().attribute("successMessage", containsString("1 producto")));
        assertThat(price(id)).isEqualByComparingTo("950");
        assertThat(amount("price_wholesale", id)).isEqualByComparingTo("450");
        assertThat(amount("cost", id)).isEqualByComparingTo("20");
    }

    @Test
    void restrictsAdministrativeControlsAndRoutesEvenWithProductUpdatePermission() throws Exception {
        product("Catálogo visible", "1020", 1, 1);
        String role = "CATALOG_TEST_" + UUID.randomUUID().toString().substring(0, 8);
        long roleId = jdbc.queryForObject("insert into roles(name) values (?) returning id", Long.class, role);
        jdbc.update("insert into role_permissions(role_id, permission_id) select ?, id from permissions where name in ('PRODUCT_READ', 'PRODUCT_UPDATE')", roleId);
        String clerk = makeUser(role);
        mvc.perform(get("/products").with(user(clerk)).param("providerId", provider.toString()).param("days", "90"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Catálogo visible")))
                .andExpect(content().string(not(containsString("price-age-days"))))
                .andExpect(content().string(not(containsString("Ver historial de ajustes"))));
        mvc.perform(post("/products/price-adjustments/preview").with(user(clerk)).with(csrf())
                        .param("type", "INCREASE").param("scope", "RETAIL").param("percentage", "15"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/products/images/export").with(user(clerk))).andExpect(status().isForbidden());
        for (String format : new String[]{"EXCEL", "PDF"}) {
            mvc.perform(get("/products/price-list/export").with(user(clerk)).param("format", format).param("type", "RETAIL"))
                    .andExpect(status().isForbidden());
        }
    }

    private ResultActions listing(String scope) throws Exception {
        return mvc.perform(get("/products").with(adminLogin()).param("providerId", provider.toString())
                .param("stock", "IN_STOCK").param("days", "30").param("priceList", scope));
    }

    private MvcResult preview(long id, String type, String percentage, String scope) throws Exception {
        return preview(type, percentage, scope, id);
    }

    private MvcResult preview(String type, String percentage, String scope, long... ids) throws Exception {
        String[] selectedIds = java.util.Arrays.stream(ids).mapToObj(Long::toString).toArray(String[]::new);
        return mvc.perform(post("/products/price-adjustments/preview").with(adminLogin()).with(csrf())
                        .param("scope", scope).param("type", type).param("percentage", percentage)
                        .param("days", "30").param("stock", "IN_STOCK").param("priceList", "ALL")
                        .param("providerId", provider.toString()).param("productIds", selectedIds))
                .andExpect(status().is3xxRedirection()).andReturn();
    }

    private ResultActions confirm(MvcResult reviewed) throws Exception {
        entityManager.flush();
        entityManager.clear();
        ResultActions response = mvc.perform(post("/products/price-adjustments/confirm").with(adminLogin()).with(csrf())
                .session((MockHttpSession) reviewed.getRequest().getSession(false))
                .param("token", reviewed.getFlashMap().get("priceConfirmationToken").toString()));
        entityManager.flush();
        return response;
    }

    private RequestPostProcessor adminLogin() {
        return user(userDetailsService.loadUserByUsername(admin));
    }

    private String makeUser(String role) {
        String email = UUID.randomUUID() + "@example.test";
        long id = jdbc.queryForObject("insert into users(email,password) values (?, 'test-unused') returning id", Long.class, email);
        jdbc.update("insert into user_roles(user_id,role_id) select ?,id from roles where name=?", id, role);
        return email;
    }

    private long product(String description, String gross, int stock, int age) {
        BigDecimal price = new BigDecimal(gross);
        return jdbc.queryForObject("""
                insert into products(provider_id,product_code,description,cost,price_wholesale_net,price_retail_net,
                    vat_rate,price_wholesale,price_retail,stock_available,stock_min,stock_max,created_at,updated_at)
                values (?,?,?,20,413.22,?,21,500,?,?,0,100,?,now()) returning id
                """, Long.class, provider, UUID.randomUUID().toString(), description,
                price.divide(new BigDecimal("1.21"), 2, java.math.RoundingMode.HALF_UP), price, stock,
                LocalDate.now(ARGENTINA_ZONE_ID).minusDays(age).atTime(17, 0));
    }

    private BigDecimal price(long id) {
        return amount("price_retail", id);
    }

    private long priceEvent(long productId, String type, LocalDate date) {
        long adjustment = jdbc.queryForObject("""
                insert into product_price_adjustments(adjustment_type, scope, products_affected, created_by, created_at)
                values (?, 'ALL', 1, 'fixture', ?) returning id
                """, Long.class, type, date.atStartOfDay());
        jdbc.update("insert into product_price_adjustment_items(adjustment_id, product_id) values (?, ?)", adjustment, productId);
        return adjustment;
    }

    private BigDecimal amount(String column, long id) {
        return jdbc.queryForObject("select " + column + " from products where id=?", BigDecimal.class, id);
    }
}
