package com.gofoody.chatbot;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts structured filters (price range, area) from natural-language queries.
 */
public class SearchFilter {
    private static final Pattern UNDER_PRICE = Pattern.compile(
            "(?:dưới|under|below|<=|<|tối đa|nhỏ hơn|ít hơn|rẻ hơn)\\s*(?:₹|vnđ|vnd|đồng|đ)?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:vnđ|vnd|đồng|đ)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern OVER_PRICE = Pattern.compile(
            "(?:trên|over|above|>=|>|tối thiểu|lớn hơn|từ)\\s*(?:₹|vnđ|vnd|đồng|đ)?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:vnđ|vnd|đồng|đ)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public String keyword;
    public BigDecimal minPrice;
    public BigDecimal maxPrice;
    public String area;

    public static SearchFilter parse(String query) {
        SearchFilter f = new SearchFilter();
        f.keyword = query == null ? "" : query;
        if (query == null || query.isBlank()) return f;

        String lower = query.toLowerCase(Locale.ROOT);
        if (lower.contains("calicut")) f.area = "CALICUT";
        else if (lower.contains("kannur")) f.area = "KANNUR";
        else if (lower.contains("tly") || lower.contains("thalassery")) f.area = "TLY";

        Matcher mUnder = UNDER_PRICE.matcher(query);
        if (mUnder.find()) {
            f.maxPrice = new BigDecimal(mUnder.group(1).replace(',', '.'));
        }
        Matcher mOver = OVER_PRICE.matcher(query);
        if (mOver.find()) {
            f.minPrice = new BigDecimal(mOver.group(1).replace(',', '.'));
        }
        return f;
    }

    public boolean matches(MenuItemDto m) {
        if (area != null && m.place != null && !area.equalsIgnoreCase(m.place)) return false;
        if (minPrice != null && BigDecimal.valueOf(m.price).compareTo(minPrice) < 0) return false;
        if (maxPrice != null && BigDecimal.valueOf(m.price).compareTo(maxPrice) > 0) return false;
        return true;
    }

    public boolean hasStructuredFilter() {
        return area != null || minPrice != null || maxPrice != null;
    }
}

