package com.sales.maidav.service.quote;

import com.sales.maidav.model.quote.Quote;
import com.sales.maidav.model.quote.QuotePriceMode;

import java.util.List;
import java.time.LocalDate;

public interface QuoteService {
    List<Quote> findAll();
    Quote findById(Long id);
    Quote create(QuotePriceMode priceMode, List<QuoteItemInput> items);
    Quote create(QuotePriceMode priceMode, List<QuoteItemInput> items, LocalDate expiresOn);
    void delete(Long id);
    void setPinned(Long id, boolean pinned);
    String previewNextQuoteNumber();
}
