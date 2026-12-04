package com.redi.tools;

import com.redi.config.AgentConfig;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * web_search / web_read 共用的只读 HTTP 抓取与 HTML→文本辅助。
 * 只发 GET,从不携带本地数据;代理取设置页 proxyHost/proxyPort,
 * 未配置时直连,失败再试本机 127.0.0.1:7897(玩家环境常见的本地代理端口)。
 */
final class WebFetch {

    private WebFetch() {
    }

    static final class Hit {
        final String title;
        final String url;
        final String snippet;

        Hit(String title, String url, String snippet) {
            this.title = title;
            this.url = url;
            this.snippet = snippet;
        }
    }

    private static InetSocketAddress proxyAddress() {
        AgentConfig cfg = AgentConfig.get();
        if (cfg.proxyHost != null && !cfg.proxyHost.isBlank() && cfg.proxyPort > 0) {
            return new InetSocketAddress(cfg.proxyHost, cfg.proxyPort);
        }
        return new InetSocketAddress("127.0.0.1", 7897);
    }

    private static HttpClient client(InetSocketAddress proxy) {
        HttpClient.Builder cb = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL);
        if (proxy != null) {
            cb.proxy(ProxySelector.of(proxy));
        }
        return cb.build();
    }

    static String get(String url, int timeoutSeconds) throws Exception {
        return get(url, timeoutSeconds, Map.of(), false);
    }

    /**
     * 依次尝试:优先代理 / 直连 / 本机 7897;全失败抛最后一个异常。
     *
     * @param extraHeaders 额外请求头(如 Cookie / Accept-Language)
     * @param preferProxy  true 时先走代理(国际站点/Bing 国际版)
     */
    static String get(String url, int timeoutSeconds, Map<String, String> extraHeaders, boolean preferProxy)
            throws Exception {
        AgentConfig cfg = AgentConfig.get();
        boolean configured = cfg.proxyHost != null && !cfg.proxyHost.isBlank() && cfg.proxyPort > 0;
        InetSocketAddress configuredProxy = configured ? proxyAddress() : null;
        InetSocketAddress fallbackProxy = new InetSocketAddress("127.0.0.1", 7897);

        java.util.List<InetSocketAddress> attempts = new java.util.ArrayList<>();
        if (preferProxy) {
            attempts.add(configuredProxy != null ? configuredProxy : fallbackProxy);
            attempts.add(null);
            if (configuredProxy != null) attempts.add(fallbackProxy);
        } else if (configured) {
            attempts.add(configuredProxy);
            attempts.add(null);
            attempts.add(fallbackProxy);
        } else {
            attempts.add(null);
            attempts.add(fallbackProxy);
        }

        Exception last = null;
        for (InetSocketAddress proxy : attempts) {
            try {
                HttpRequest.Builder rb = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(Math.max(3, timeoutSeconds)))
                        .header("User-Agent",
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                        .GET();
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    rb.header(e.getKey(), e.getValue());
                }
                HttpResponse<String> resp = client(proxy)
                        .send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    return resp.body();
                }
                last = new Exception("HTTP " + resp.statusCode()
                        + (proxy == null ? "(直连)" : "(经代理 " + proxy + ")"));
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Exception("请求失败");
    }

    // ---------------- HTML → 纯文本 ----------------

    static String stripTags(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article)>", "\n");
        s = s.replaceAll("<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&mdash;", "—").replace("&middot;", "·")
                .replace("&#x27;", "'").replace("&#x2F;", "/");
        // 数字实体(中文站点常见)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(\\d+);").matcher(s);
        StringBuilder decoded = new StringBuilder();
        while (m.find()) {
            try {
                m.appendReplacement(decoded, java.util.regex.Matcher.quoteReplacement(
                        new String(Character.toChars(Integer.parseInt(m.group(1))))));
            } catch (Exception e) {
                m.appendReplacement(decoded, "");
            }
        }
        m.appendTail(decoded);
        s = decoded.toString();
        s = s.replaceAll("[ \\t\\x0B\\f\\r]+", " ");
        s = s.replaceAll(" ?\\n ?", "\n");
        s = s.replaceAll("\n{3,}", "\n\n");
        return s.trim();
    }

    /** 严格去标签(保留 <strong> 内文字紧邻,不插空格),用于 Bing 标题/摘要清洗。 */
    static String cleanInline(String html) {
        if (html == null) return "";
        String s = html.replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&mdash;", "—").replace("&middot;", "·")
                .replace("&#x27;", "'");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** 当前百度/必应常见 k=v 表单编码(GET)。 */
    static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static Map<String, String> headers(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }
}
