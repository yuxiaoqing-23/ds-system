package com.ds.system.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 检索器实现:本地 TF-IDF(词袋)+ 余弦相似度,纯 JDK 实现、无外部依赖。
 *
 * <p>对齐 Python 版 app.rag.vectorstore.TfidfRetriever 的行为(演示期免
 * embedding key / 免网络调用,确定性高、可重复;retrieve(query, top_k) 接口
 * 与 embedding 方案一致,后续可平滑替换):
 * <ul>
 *   <li>分词:ASCII 词(小写)+ 中文相邻二字组(中文无空格,字组是无需词典的
 *       稳妥近似;查询与文档两侧同构,匹配不受影响);</li>
 *   <li>权重:sublinear tf(1+log tf)与平滑 idf(log((1+N)/(1+df))+1),
 *       与 sklearn TfidfVectorizer 默认参数一致;</li>
 *   <li>相似度:L2 归一化后的余弦;相关度为 0 的视为不命中直接截断。</li>
 * </ul>
 */
@Component
public class TfidfRetriever {

    private static final Logger log = LoggerFactory.getLogger(TfidfRetriever.class);

    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z0-9]+");

    private final List<Document> docs;
    /** 词项 → 文档频率(DF)。 */
    private final Map<String, Integer> documentFrequency = new HashMap<>();
    /** 每篇文档的 词项 → 词频(TF) 及归一化 TF-IDF 向量。 */
    private final List<Map<String, Integer>> termFrequencies = new ArrayList<>();
    private final List<Map<String, Double>> vectors = new ArrayList<>();

    public TfidfRetriever(ShippingDocuments shippingDocuments) {
        this.docs = shippingDocuments.loadDocuments();
        if (docs.isEmpty()) {
            throw new IllegalArgumentException("TfidfRetriever 需要非空文档列表");
        }
        // 统计 DF 与每篇文档 TF
        for (Document doc : docs) {
            List<String> tokens = tokenize(doc.getPageContent());
            Map<String, Integer> tf = new HashMap<>();
            for (String token : tokens) {
                tf.merge(token, 1, Integer::sum);
            }
            termFrequencies.add(tf);
            for (String term : tf.keySet()) {
                documentFrequency.merge(term, 1, Integer::sum);
            }
        }
        // 构建归一化 TF-IDF 向量
        for (Map<String, Integer> tf : termFrequencies) {
            vectors.add(normalize(tfidf(tf)));
        }
        log.info("[RAG] 检索器初始化完成 | 文档数={} | 词表大小={}",
                docs.size(), documentFrequency.size());
    }

    /** ASCII 词 + 中文二字组。 */
    static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = ASCII_WORD.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group().toLowerCase());
        }
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                cjk.append(c);
            } else {
                flushCjk(cjk, tokens);
            }
        }
        flushCjk(cjk, tokens);
        return tokens;
    }

    private static void flushCjk(StringBuilder cjk, List<String> tokens) {
        if (cjk.length() == 0) {
            return;
        }
        String s = cjk.toString();
        if (s.length() == 1) {
            tokens.add(s);
        } else {
            for (int i = 0; i < s.length() - 1; i++) {
                tokens.add(s.substring(i, i + 2));
            }
        }
        cjk.setLength(0);
    }

    /** TF-IDF 权重(未归一化):sublinear tf × smooth idf。 */
    private Map<String, Double> tfidf(Map<String, Integer> tf) {
        Map<String, Double> weights = new HashMap<>();
        int n = docs.size();
        for (Map.Entry<String, Integer> entry : tf.entrySet()) {
            String term = entry.getKey();
            int count = entry.getValue();
            double tfWeight = 1.0 + Math.log(count);
            int df = documentFrequency.getOrDefault(term, 0);
            double idf = Math.log((1.0 + n) / (1.0 + df)) + 1.0;
            weights.put(term, tfWeight * idf);
        }
        return weights;
    }

    private static Map<String, Double> normalize(Map<String, Double> weights) {
        double sumSquares = 0.0;
        for (double w : weights.values()) {
            sumSquares += w * w;
        }
        double norm = Math.sqrt(sumSquares);
        Map<String, Double> normalized = new HashMap<>();
        if (norm > 0) {
            for (Map.Entry<String, Double> entry : weights.entrySet()) {
                normalized.put(entry.getKey(), entry.getValue() / norm);
            }
        }
        return normalized;
    }

    /**
     * 按相关度返回前 top_k 条文档;相关度为 0 的视为不命中,直接截断。
     */
    public List<Document> retrieve(String query, int topK) {
        log.info("[RAG] 检索开始 | query={} | top_k={}", query, topK);
        if (query == null || query.isBlank()) {
            log.warn("[RAG] 检索中止:query 为空");
            return List.of();
        }
        Map<String, Integer> queryTf = new HashMap<>();
        for (String token : tokenize(query)) {
            queryTf.merge(token, 1, Integer::sum);
        }
        Map<String, Double> queryVector = normalize(tfidf(queryTf));

        List<double[]> scores = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            scores.add(new double[]{i, cosine(queryVector, vectors.get(i))});
        }
        scores.sort((a, b) -> Double.compare(b[1], a[1]));

        List<Document> out = new ArrayList<>();
        for (double[] score : scores) {
            if (out.size() >= topK) {
                break;
            }
            if (score[1] <= 0) {
                break;
            }
            Document src = docs.get((int) score[0]);
            Map<String, Object> metadata = new LinkedHashMap<>(src.getMetadata());
            metadata.put("score", Math.round(score[1] * 10000.0) / 10000.0);
            out.add(new Document(src.getPageContent(), metadata));
        }
        log.info("[RAG] 检索完成 | 命中 {} 条", out.size());
        return out;
    }

    private static double cosine(Map<String, Double> a, Map<String, Double> b) {
        Map<String, Double> smaller = a.size() <= b.size() ? a : b;
        Map<String, Double> larger = smaller == a ? b : a;
        double dot = 0.0;
        for (Map.Entry<String, Double> entry : smaller.entrySet()) {
            Double other = larger.get(entry.getKey());
            if (other != null) {
                dot += entry.getValue() * other;
            }
        }
        return dot;
    }
}
