package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class HrmsHttpTarget {
    static final String IDENTITY_PARAM = "rlzy_id";
    private static final String ACTOR_ID = "{{actor.rlzyId}}";
    private static final Pattern QUERY_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");
    private static final Pattern DOT_SEGMENT = Pattern.compile("(?:^|/)\\.{1,2}(?:$|/)");

    private final URI base;
    private final Set<String> allowedHosts;

    HrmsHttpTarget(URI base, Set<String> allowedHosts) {
        SpiChecks.require(base != null && !base.isOpaque() && base.getHost() != null && base.getUserInfo() == null
                && base.getFragment() == null && base.getQuery() == null
                && ("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                && (base.getPort() == -1 || base.getPort() > 0 && base.getPort() <= 65535)
                && base.normalize().equals(base), "hrms.baseUrl");
        this.base = base;
        this.allowedHosts = SpiChecks.names(allowedHosts, "hrms.allowedHosts").stream()
                .map(HrmsHttpTarget::normalizeHost).collect(Collectors.toUnmodifiableSet());
        requireAllowed(base);
    }

    Route compile(HttpToolSpec spec, JsonNode schema) {
        String[] route = spec.pathTemplate().split("\\?", 2);
        String path = route[0];
        SpiChecks.require(path.startsWith("/") && !path.startsWith("//") && !path.contains("//")
                && !path.contains("#") && !path.contains("\\") && !path.contains("%"), "httpSpec.pathTemplate");
        var segments = List.of(path.substring(1).split("/", -1));
        for (String segment : segments) {
            requireSafeSegment(segment);
            HttpTemplate.validate(segment, schema);
        }
        var query = new LinkedHashMap<String, String>();
        if (route.length == 2) {
            for (String item : route[1].split("&", -1)) {
                var pair = item.split("=", 2);
                SpiChecks.require(pair.length == 2, "httpSpec.pathTemplate.query");
                addQuery(query, pair[0], pair[1], schema);
            }
        }
        spec.queryMap().forEach((key, value) -> addQuery(query, key, value, schema));
        query.put(IDENTITY_PARAM, ACTOR_ID);
        return new Route(segments, Map.copyOf(query));
    }

    private static void addQuery(Map<String, String> query, String key, String value, JsonNode schema) {
        SpiChecks.require(QUERY_KEY.matcher(key).matches() && !query.containsKey(key), "httpSpec.queryMap");
        SpiChecks.require(!key.equalsIgnoreCase(IDENTITY_PARAM) || IDENTITY_PARAM.equals(key) && ACTOR_ID.equals(value),
                "httpSpec.queryMap.rlzy_id");
        HttpTemplate.validate(value, schema);
        query.put(key, value);
    }

    URI resolve(Route route, ToolInvocation invocation) {
        var uri = baseUri();
        var parameters = new LinkedHashMap<String, String>();
        for (String template : route.segments()) {
            String segment = HttpTemplate.render(template, invocation);
            requireSafeSegment(segment);
            if (segment.isEmpty()) {
                uri.path("/");
                continue;
            }
            uri.pathSegment(variable(parameters, segment));
        }
        route.query().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry ->
                uri.queryParam(entry.getKey(), variable(parameters, HttpTemplate.render(entry.getValue(), invocation))));
        return resolve(uri, parameters);
    }

    URI resolve(String path, Map<String, String> query) {
        var uri = baseUri().path(path);
        var parameters = new LinkedHashMap<String, String>();
        query.forEach((key, value) -> uri.queryParam(key, variable(parameters, value)));
        return resolve(uri, parameters);
    }

    private UriComponentsBuilder baseUri() {
        var uri = UriComponentsBuilder.newInstance().scheme(base.getScheme()).host(base.getHost()).port(base.getPort());
        String prefix = base.getPath();
        if (prefix != null && !prefix.isEmpty()) {
            uri.path(prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix);
        }
        return uri;
    }

    private URI resolve(UriComponentsBuilder uri, Map<String, String> parameters) {
        URI result = uri.encode().buildAndExpand(parameters).toUri();
        requireAllowed(result);
        return result;
    }

    static String testPathPrefix(String path) {
        configuredPath(path, "hrms.testPathPrefixes");
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    static String configuredPath(String path, String field) {
        SpiChecks.require(path != null && path.matches("/[A-Za-z0-9_.~-]+(?:/[A-Za-z0-9_.~-]+)*/?")
                && !DOT_SEGMENT.matcher(path).find(), field);
        return path;
    }

    boolean allowsTestPath(URI resolved, List<String> prefixes) {
        String basePath = base.getPath();
        String root = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
        String raw = resolved.getRawPath();
        String path = resolved.getPath();
        // 路由授权按段匹配。拒绝代理可能二次解码或按矩阵参数处理的路径分隔符。
        if (raw.toLowerCase(Locale.ROOT).contains("%2f") || path.contains(";") || !path.startsWith(root + "/")) {
            return false;
        }
        String route = path.substring(root.length());
        return prefixes.stream().anyMatch(prefix -> route.equals(prefix) || route.startsWith(prefix + "/"));
    }

    private static String variable(Map<String, String> parameters, String value) {
        String variable = "value" + parameters.size();
        parameters.put(variable, value);
        return "{" + variable + "}";
    }

    private void requireAllowed(URI uri) {
        if (uri.getHost() == null || !allowedHosts.contains(normalizeHost(uri.getHost()))
                || !normalizeHost(base.getHost()).equals(normalizeHost(uri.getHost()))
                || !base.getScheme().equalsIgnoreCase(uri.getScheme()) || base.getPort() != uri.getPort()
                || uri.getUserInfo() != null) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "HTTP 工具目标不在 HRMS 白名单内");
        }
    }

    private static String normalizeHost(String host) {
        return host.toLowerCase(Locale.ROOT);
    }

    private static void requireSafeSegment(String segment) {
        SpiChecks.require(!segment.contains("\\") && !segment.contains("%")
                && segment.chars().noneMatch(Character::isISOControl)
                && !DOT_SEGMENT.matcher(segment).find(), "httpSpec.pathTemplate");
    }

    record Route(List<String> segments, Map<String, String> query) {
    }
}
