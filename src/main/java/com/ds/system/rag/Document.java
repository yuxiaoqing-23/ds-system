package com.ds.system.rag;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RAG 文档(对齐 Python 版 langchain_core.documents.Document 的最小字段集):
 * page_content + metadata(source / score)。
 */
public class Document {

    private final String pageContent;
    private final Map<String, Object> metadata;

    public Document(String pageContent, Map<String, Object> metadata) {
        this.pageContent = pageContent;
        this.metadata = metadata == null ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata);
    }

    public String getPageContent() {
        return pageContent;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }
}
