package com.medcollect;

import static com.medcollect.Support.*;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.web.server.ResponseStatusException;

final class CaptureIdentity {
    private static final Set<String> TRACKING = Set.of("fbclid", "gclid", "msclkid", "dclid");
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

    private CaptureIdentity() {}

    static boolean business(String source, String reference) {
        return "4.23 知识管理".equals(source) && trim(reference).startsWith("CDSS:");
    }

    static boolean comparableFile(String format, String source, String reference) {
        return !"METADATA".equals(format) && !business(source, reference);
    }

    static String originKey(String address) {
        if (trim(address).isEmpty()) return null;
        try {
            var uri = httpUri(address);
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            String authority = uri.getHost().toLowerCase(Locale.ROOT);
            if (port != -1 && port != (scheme.equals("https") ? 443 : 80)) authority += ":" + port;
            String query = uri.getRawQuery() == null ? "" : Arrays.stream(uri.getRawQuery().split("&", -1))
                    .filter(part -> !tracking(part))
                    .collect(Collectors.joining("&"));
            String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            if ("/".equals(path) && query.isEmpty()) return null;
            return sha(scheme + "://" + authority + path + (query.isEmpty() ? "" : "?" + query));
        } catch (ResponseStatusException invalid) {
            return null;
        }
    }

    private static boolean tracking(String pair) {
        int equals = pair.indexOf('=');
        String name = (equals < 0 ? pair : pair.substring(0, equals)).toLowerCase(Locale.ROOT);
        return name.startsWith("utm_") || TRACKING.contains(name);
    }

    static String doiKey(String reference, String address) {
        String doi = BusinessKnowledge.firstDoi(reference, address);
        return doi.isEmpty() ? null : sha(doi);
    }

    static String bodyHash(Document document, String title) {
        Element body = document.selectFirst("[itemprop=articleBody], #article-content, .article-content, .article-body, .content.listcon > .con");
        if (body == null) body = document.selectFirst("article, main, [role=main]");
        if (body == null || CaptureQuality.genericLabel(title)) return null;
        body = body.clone();
        body.select("nav, footer, aside, script, style, noscript, [role=navigation], [role=contentinfo], "
                + ".breadcrumb, .breadcrumbs, .site-header, .site-footer, .share-tools, .related-articles").remove();
        String text = normalized(body.text());
        if (text.indexOf('\ufffd') >= 0 || text.codePoints().filter(Character::isLetterOrDigit).limit(240).count() < 240) return null;
        var signature = new StringBuilder("html-body-v1\n").append(normalized(title)).append('\n').append(text);
        document.select("meta[name=citation_doi], meta[name=citation_author], meta[name=citation_publication_date], meta[property=article:published_time]")
                .forEach(meta -> signature.append('\n').append((meta.attr("name") + meta.attr("property")).toLowerCase(Locale.ROOT))
                        .append('|').append(normalized(meta.attr("content"))));
        // Include figures, math, units expressed as super/subscripts, table structure and referenced files.
        for (Element element : body.select("img, source, audio, video, object, embed, iframe, svg, math, sup, sub, tr, td, th, a[href]")) {
            switch (element.normalName()) {
                case "img", "source", "audio", "video", "object", "embed", "iframe" -> signature.append('\n').append(element.normalName())
                        .append('|').append(element.absUrl("src")).append('|').append(element.absUrl("data-src"))
                        .append('|').append(element.absUrl("data-original")).append('|').append(element.absUrl("data"))
                        .append('|').append(element.absUrl("poster")).append('|').append(element.attr("srcset"))
                        .append('|').append(element.attr("alt"));
                case "a" -> {
                    String url = element.absUrl("href");
                    if (url.matches("(?i).+\\.(?:pdf|docx?|xlsx?|csv|zip)(?:[?#].*)?$") || element.hasAttr("download")) {
                        signature.append("\nattachment|").append(url);
                    }
                }
                case "svg", "math" -> signature.append('\n').append(element.outerHtml());
                default -> signature.append('\n').append(element.normalName()).append('|').append(normalized(element.text()))
                        .append('|').append(element.attr("colspan")).append('|').append(element.attr("rowspan"));
            }
        }
        return sha(signature.toString());
    }

    static String normalized(String value) {
        return SPACES.matcher(trim(value)).replaceAll(" ").strip();
    }
}
