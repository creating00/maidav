package com.sales.maidav.service.product;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class MonthlyPriceFilterTest {
    @Test
    void includesTheFifteenthAndEndsOnTheThirtiethOrLastDayOfFebruary() {
        assertThat(MonthlyPriceFilter.Period.forDay(LocalDate.of(2026, 12, 14)).open()).isFalse();
        assertThat(MonthlyPriceFilter.Period.forDay(LocalDate.of(2026, 12, 15)).open()).isTrue();
        assertThat(MonthlyPriceFilter.Period.forDay(LocalDate.of(2026, 12, 30)).open()).isTrue();
        assertThat(MonthlyPriceFilter.Period.forDay(LocalDate.of(2026, 12, 31)).open()).isFalse();

        LocalDate leapDay = LocalDate.of(2028, 2, 29);
        assertThat(MonthlyPriceFilter.Period.forDay(leapDay).lastDay()).isEqualTo(leapDay);
        assertThat(MonthlyPriceFilter.Period.forDay(leapDay).open()).isTrue();
        LocalDate lastDayOfFebruary = LocalDate.of(2027, 2, 28);
        assertThat(MonthlyPriceFilter.Period.forDay(lastDayOfFebruary).lastDay()).isEqualTo(lastDayOfFebruary);
        assertThat(MonthlyPriceFilter.Period.forDay(lastDayOfFebruary).open()).isTrue();
    }
}
