package com.gofoody.chatbot;

import java.util.*;

/**
 * In-memory TF-IDF + Cosine Similarity Vector Store with bilingual EN<->VI synonyms
 * and structured SearchFilter support (area, price range).
 */
public class VectorStore {
    public static final class Doc {
        public final MenuItemDto item;
        public final Map<String, Double> vector;
        Doc(MenuItemDto item, Map<String, Double> vector) {
            this.item = item;
            this.vector = vector;
        }
    }

    public static final class ScoredDoc {
        public final MenuItemDto item;
        public final double score;
        ScoredDoc(MenuItemDto item, double score) {
            this.item = item;
            this.score = score;
        }
    }

    private final List<Doc> docs = new ArrayList<>();
    private final Map<String, Double> idf = new HashMap<>();

    public static String docText(MenuItemDto m) {
        StringBuilder sb = new StringBuilder();
        if (m.name != null) sb.append(m.name).append(' ');
        if (m.description != null) sb.append(m.description).append(' ');
        if (m.restaurantName != null) sb.append(m.restaurantName).append(' ');
        if (m.place != null) sb.append(m.place).append(' ');
        return sb.toString().trim();
    }

    public synchronized void build(List<MenuItemDto> items) {
        docs.clear();
        idf.clear();
        if (items == null || items.isEmpty()) return;

        List<List<String>> tokenized = new ArrayList<>();
        Map<String, Integer> df = new HashMap<>();
        for (MenuItemDto m : items) {
            List<String> toks = tokenize(docText(m));
            tokenized.add(toks);
            for (String t : new HashSet<>(toks)) df.merge(t, 1, Integer::sum);
        }
        int n = items.size();
        for (Map.Entry<String, Integer> e : df.entrySet()) {
            idf.put(e.getKey(), Math.log((1.0 + n) / (1.0 + e.getValue())) + 1.0);
        }
        for (int i = 0; i < items.size(); i++) {
            docs.add(new Doc(items.get(i), tfidf(tokenized.get(i), idf)));
        }
    }

    public synchronized List<ScoredDoc> retrieve(String query, int topK, double minScore, SearchFilter filter) {
        if (docs.isEmpty()) return List.of();
        Map<String, Double> qvec = tfidf(tokenize(query == null ? "" : query), idf);
        double qnorm = norm(qvec);

        List<ScoredDoc> scored = new ArrayList<>();
        for (Doc d : docs) {
            if (filter != null && !filter.matches(d.item)) continue;
            if (qnorm == 0) {
                if (filter != null && filter.hasStructuredFilter()) {
                    scored.add(new ScoredDoc(d.item, 0.5));
                }
                continue;
            }
            double score = dot(qvec, d.vector) / qnorm;
            if (score >= minScore) {
                scored.add(new ScoredDoc(d.item, score));
            }
        }

        // If user asked purely by price/area filter ("món dưới 100") and no lexical match met minScore
        if (scored.isEmpty() && filter != null && filter.hasStructuredFilter()) {
            for (Doc d : docs) {
                if (filter.matches(d.item)) scored.add(new ScoredDoc(d.item, 0.5));
            }
        }

        String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        if (lower.contains("rẻ nhất") || lower.contains("cheapest") || lower.contains("giá rẻ")) {
            scored.sort(Comparator.comparingDouble(a -> a.item.price));
        } else {
            scored.sort((a, b) -> Double.compare(b.score, a.score));
        }
        return scored.subList(0, Math.min(topK, scored.size()));
    }

    public synchronized int size() { return docs.size(); }
    public synchronized boolean isEmpty() { return docs.isEmpty(); }

    private static final Map<String, List<String>> SYN = new HashMap<>();
    static {
        group("chicken", "gà", "ga");
        group("rice", "cơm", "com");
        group("coffee", "cà phê", "ca phe", "cafe", "càphê", "caphe");
        group("ice", "kem");
        group("cream", "kem");
        group("burger", "bánh burger", "hamburger", "bánh mì kẹp");
        group("naan", "bánh naan");
        group("dosa", "bánh dosa", "bánh kếp");
        group("veg", "veggie", "vegetable", "chay", "rau");
        group("fried", "chiên", "rán");
        group("butter", "bơ");
        group("pizza", "bánh pizza");
        group("chocolate", "socola", "sôcôla");
        group("crispy", "giòn");
        group("hot", "nóng");
        group("spicy", "cay");
        group("food", "đồ ăn", "mon an");
        group("menu", "thực đơn", "thuc don");
        group("dish", "món", "món ăn", "mon an");
        group("drink", "đồ uống", "do uong");
        group("cheap", "rẻ", "re");
        group("price", "giá", "gia");
        group("combo", "phần", "phan");
    }

    private static void group(String... args) {
        Set<String> terms = new LinkedHashSet<>();
        for (String a : args) {
            for (String w : a.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
                if (!w.isEmpty()) terms.add(w);
            }
        }
        for (String a : terms) {
            for (String b : terms) {
                if (!a.equals(b)) SYN.computeIfAbsent(a, k -> new ArrayList<>()).add(b);
            }
        }
    }

    static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isBlank()) return out;
        for (String t : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (t.length() < 2 || t.matches("\\d+")) continue;
            out.add(t);
            List<String> syns = SYN.get(t);
            if (syns != null) out.addAll(syns);
        }
        return out;
    }

    private static Map<String, Double> tfidf(List<String> tokens, Map<String, Double> idf) {
        Map<String, Double> tf = new HashMap<>();
        for (String t : tokens) tf.merge(t, 1.0, Double::sum);
        Map<String, Double> v = new HashMap<>();
        for (Map.Entry<String, Double> e : tf.entrySet()) {
            Double w = idf.get(e.getKey());
            if (w == null) continue;
            v.put(e.getKey(), e.getValue() * w);
        }
        double n = norm(v);
        if (n > 0) for (Map.Entry<String, Double> e : v.entrySet()) e.setValue(e.getValue() / n);
        return v;
    }

    private static double dot(Map<String, Double> a, Map<String, Double> b) {
        if (a.size() > b.size()) { Map<String, Double> t = a; a = b; b = t; }
        double sum = 0;
        for (Map.Entry<String, Double> e : a.entrySet()) {
            Double y = b.get(e.getKey());
            if (y != null) sum += e.getValue() * y;
        }
        return sum;
    }

    private static double norm(Map<String, Double> v) {
        double s = 0;
        for (double w : v.values()) s += w * w;
        return Math.sqrt(s);
    }
}

