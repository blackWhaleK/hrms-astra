package com.company.hrms.astra.search.es7;

import org.apache.http.Header;
import org.apache.http.HttpEntityEnclosingRequest;
import org.apache.http.HttpHeaders;
import org.apache.http.HttpRequest;
import org.apache.http.HttpRequestInterceptor;
import org.apache.http.impl.nio.client.HttpAsyncClientBuilder;
import org.apache.http.message.BasicHeader;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.RestClientBuilderCustomizer;

/** 统一 Boot 客户端的 ES7 协议头，无状态，可供所有请求共享。 */
@AutoConfiguration
public class Es7ClientConfiguration implements RestClientBuilderCustomizer {
    private static final String JSON = "application/vnd.elasticsearch+json; compatible-with=7";
    private static final String NDJSON = "application/x-ndjson";

    @Override
    public void customize(RestClientBuilder builder) {
        builder.setDefaultHeaders(new Header[]{new BasicHeader(HttpHeaders.ACCEPT, JSON)});
    }

    @Override
    public void customize(HttpAsyncClientBuilder builder) {
        // ES8 Transport 会覆盖默认头，必须在请求发出前统一替换，并保留批量写入的行边界。
        builder.addInterceptorLast((HttpRequestInterceptor) (request, context) -> applyHeaders(request));
    }

    static void applyHeaders(HttpRequest request) {
        request.setHeader(HttpHeaders.ACCEPT, JSON);
        if (request instanceof HttpEntityEnclosingRequest body && body.getEntity() != null) {
            String path = request.getRequestLine().getUri().split("[?]", 2)[0];
            request.setHeader(HttpHeaders.CONTENT_TYPE, path.endsWith("/_bulk") ? NDJSON : JSON);
        }
    }
}
