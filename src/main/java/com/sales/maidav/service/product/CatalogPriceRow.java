package com.sales.maidav.service.product;

import com.sales.maidav.model.product.Product;

import java.time.LocalDate;

public record CatalogPriceRow(Product product, LocalDate wholesaleDate, LocalDate retailDate) {}
