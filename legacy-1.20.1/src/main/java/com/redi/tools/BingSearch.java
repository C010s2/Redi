package com.redi.tools;

import com.redi.config.AgentConfig;

import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * 必应免密钥搜索客户端(移植自 pyjs/python/bing/bing_search.py 的 RSS/HTML 双通道实现)。
 *
 * <p>要点:</p>
 * <ul>
 *   <li><b>RSS 通道优先</b>({@code ?format=rss}):两版都可用、无需登录 cookie、链接是明文直链;</li>
 *   <li>国内版 cn.bing.com 直连即可;国际版 www.bing.com 需要海外出口,优先走代理,并显式带 mkt;</li>
 *   <li>HTML 通道兜底:解析 {@code li.b_algo} 的标题/摘要/cite,国际版的 bing.com/ck/a 跳转链
 *       按 {@code u=a1<base64url>} 解码还原真实 URL;</li>
 *   <li>带持久 MUID cookie(Bing 对长期 MUID 累积信任,site: 等高级语法更稳);
 *       资源缺失时静默跳过;</li>
 *   <li>摘要头部的日期(2023年11月9日 / Nov 9, 2023 / 3天前)剥离到 date 字段。</li>
 * </ul>
 */
public final class BingSearch {

    public record Result(int rank, String title, String url, String snippet, String date, String source) {
    }

    private static final String MUID_PATTERN = "[0-9A-Fa-f]{32}";

    /** 常见日期样式(与 Python 版一致)。 */
    private static final Pattern DATE_RE = Pattern.compile(
            "(\\d{4}年\\d{1,2}月\\d{1,2}日"
                    + "|\\d{1,2}月\\d{1,2}日"
                    + "|\\d+\\s*(?:天|小时|分钟|周|个月|秒)前"
                    + "|[A-Z][a-z]{2,8}\\s+\\d{1,2},\\s*\\d{4}"
                    + "|\\d{1,2}\\s+[A-Z][a-z]{2,8}\\s+\\d{4}"
                    + "|\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2})");

    private static final Pattern CK_U = Pattern.compile("[?&]u=a1([A-Za-z0-9_\\-]+)");

    private BingSearch() {
    }

    /** 搜索入口:CN RSS → Global RSS → CN HTML → Global HTML,返回去重后的前 limit 条。 */
    public static List<Result> search(String query, int limit) throws Exception {
        int want = Math.max(1, Math.min(20, limit));
        String engine = AgentConfig.get().searchEngine;
        boolean globalFirst = engine != null && engine.equalsIgnoreCase("global");

        List<Result> out = new ArrayList<>();
        Exception last = null;
        String[] order = globalFirst
                ? new String[]{"global", "cn"}
                : new String[]{"cn", "global"};
        for (String eng : order) {
            for (String protocol : new String[]{"rss", "html"}) {
                try {
                    List<Result> r = fetch(eng, protocol, query, want);
                    if (!r.isEmpty()) {
                        out = dedup(r, want);
                        return out;
                    }
                } catch (Exception e) {
                    last = e;
                }
            }
        }
        if (out.isEmpty() && last != null) {
            throw last;
        }
        return out;
    }

    private static List<Result> fetch(String engine, String protocol, String query, int limit) throws Exception {
        boolean global = "global".equals(engine);
        String base = global ? "https://www.bing.com" : "https://cn.bing.com";
        String mkt = global ? "en-US" : "zh-CN";
        StringBuilder url = new StringBuilder(base).append("/search?q=").append(WebFetch.urlEncode(query))
                .append("&mkt=").append(mkt);
        if (global) {
            url.append("&setlang=en");
        }
        url.append("&count=").append(Math.max(10, limit)).append("&first=1");
        if ("rss".equals(protocol)) {
            url.append("&format=rss");
        }

        String muid = muid();
        Map<String, String> headers = WebFetch.headers(
                "Cookie", muid == null ? "" : "MUID=" + muid,
                "Referer", base + "/");
        String body = WebFetch.get(url.toString(), 20, headers, global);
        List<Result> list = "rss".equals(protocol)
                ? parseRss(body, engine, limit)
                : parseHtml(body, engine);
        return list.size() > limit ? new ArrayList<>(list.subList(0, limit)) : list;
    }

    // ---------------------------------------------------------------- RSS

    private static List<Result> parseRss(String xml, String engine, int limit) {
        List<Result> out = new ArrayList<>();
        String cleaned = xml == null ? "" : xml.replace("\uFEFF", "").trim();
        if (cleaned.isEmpty()) return out;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            Document doc = b.parse(new InputSource(new StringReader(cleaned)));
            NodeList items = doc.getElementsByTagName("item");
            int rank = 0;
            for (int i = 0; i < items.getLength() && rank < limit; i++) {
                Node n = items.item(i);
                if (!(n instanceof Element item)) continue;
                String title = WebFetch.cleanInline(text(item, "title"));
                String link = text(item, "link").trim();
                if (link.isEmpty()) continue;
                String snippet = WebFetch.cleanInline(text(item, "description"));
                String pub = text(item, "pubDate").trim();
                String date = pub.isEmpty() ? null : pub;
                String[] sd = stripDate(snippet);
                snippet = sd[0];
                if (date == null) date = sd[1];
                rank++;
                out.add(new Result(rank, title.isEmpty() ? link : title, decodeCk(link),
                        snippet, date, hostOf(link)));
            }
        } catch (Exception ignored) {
            // RSS 解析失败 → 交给调用方走 HTML 通道;不在此处抛错
        }
        return out;
    }

    private static String text(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        if (nl.getLength() == 0) return "";
        return nl.item(0).getTextContent() == null ? "" : nl.item(0).getTextContent();
    }

    // ---------------------------------------------------------------- HTML

    private static final Pattern ALGO = Pattern.compile("<li class=\"b_algo\".*?</li>", Pattern.DOTALL);
    private static final Pattern A_LINK = Pattern.compile(
            "<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern CAPTION = Pattern.compile("b_caption[^>]*>\\s*<p[^>]*>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern PARA = Pattern.compile("<p[^>]*>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern CITE = Pattern.compile("<cite[^>]*>([^<]+)</cite>");
    private static final Pattern NEWS_DT = Pattern.compile("<span class=\"news_dt\"[^>]*>([^<]+)</span>");

    private static List<Result> parseHtml(String html, String engine) {
        List<Result> out = new ArrayList<>();
        if (html == null || html.isEmpty()) return out;
        Matcher li = ALGO.matcher(html);
        int rank = 0;
        while (li.find()) {
            String block = li.group();
            Matcher a = A_LINK.matcher(block);
            if (!a.find()) continue;
            String raw = htmlUnescape(a.group(1));
            String title = WebFetch.cleanInline(a.group(2));
            if (title.isEmpty()) continue;
            if (raw.startsWith("/")) continue; // 站内跳转丢弃
            String snippet = "";
            Matcher cap = CAPTION.matcher(block);
            if (cap.find()) {
                snippet = WebFetch.cleanInline(cap.group(1));
            } else {
                Matcher p = PARA.matcher(block);
                if (p.find()) snippet = WebFetch.cleanInline(p.group(1));
            }
            String date = null;
            Matcher nd = NEWS_DT.matcher(block);
            if (nd.find()) {
                date = WebFetch.cleanInline(nd.group(1));
            }
            String[] sd = stripDate(snippet);
            snippet = sd[0];
            if (date == null) date = sd[1];
            String cite = "";
            Matcher c = CITE.matcher(block);
            if (c.find()) cite = WebFetch.cleanInline(c.group(1));
            rank++;
            out.add(new Result(rank, title, decodeCk(raw), snippet, date,
                    cite.isEmpty() ? hostOf(raw) : cite));
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private static List<Result> dedup(List<Result> list, int limit) {
        List<Result> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Result r : list) {
            if (r.url() == null || r.url().isBlank() || !seen.add(r.url())) continue;
            out.add(new Result(out.size() + 1, r.title(), r.url(), r.snippet(), r.date(), r.source()));
            if (out.size() >= limit) break;
        }
        return out;
    }

    /** 国际版 bing.com/ck/a?...u=a1<base64url> → 真实 URL;非 ck 链接原样返回。 */
    static String decodeCk(String url) {
        if (url == null || !url.contains("bing.com/ck/a")) return url;
        Matcher m = CK_U.matcher(url);
        if (!m.find()) return url;
        String b64 = m.group(1);
        int pad = (4 - b64.length() % 4) % 4;
        b64 = b64 + "=".repeat(pad);
        try {
            String real = new String(Base64.getUrlDecoder().decode(b64), StandardCharsets.UTF_8);
            return real.isBlank() ? url : real;
        } catch (Exception e) {
            return url;
        }
    }

    /** 从摘要头部剥离日期;返回 [剩余摘要, 日期]。 */
    private static String[] stripDate(String snippet) {
        if (snippet == null || snippet.isEmpty()) return new String[]{"", null};
        Matcher m = DATE_RE.matcher(snippet);
        if (!m.find()) return new String[]{snippet, null};
        String date = m.group(1);
        String rest = (snippet.substring(0, m.start()) + snippet.substring(m.end())).trim();
        rest = rest.replaceAll("^[\\s·•」，,]+", "");
        return new String[]{rest.isEmpty() ? snippet : rest, date};
    }

    private static String hostOf(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    private static String htmlUnescape(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">");
    }

    /** 读取随模组分发的持久 MUID(资源不存在返回 null)。 */
    private static String muid() {
        try (InputStream in = BingSearch.class.getResourceAsStream("/assets/redi/bing/muid.txt")) {
            if (in == null) return null;
            String v = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            return v.matches(MUID_PATTERN) ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 引擎固定为配置项(默认 cn);给工具展示用。 */
    public static String engineLabel() {
        String e = AgentConfig.get().searchEngine;
        return e != null && e.equalsIgnoreCase("global") ? "Bing 国际版" : "Bing 国内版";
    }

    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
