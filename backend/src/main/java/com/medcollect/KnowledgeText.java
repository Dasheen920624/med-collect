package com.medcollect;

import static com.medcollect.Support.limit;
import static com.medcollect.Support.trim;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Separates explicit bibliographic labels from medical text without editing the archived original. */
final class KnowledgeText {
    static final String SOURCE = "laiyuan";
    record Separated(String summary, Map<String,String> fields) {}
    private static final Pattern TITLE_PREFIX = Pattern.compile(
            "^(?:据\\h*)?([^《》\\s。，：]{0,65})《([^》]{1,240})》\\h*(?:记载|指出|介绍|说明)?\\h*[，,。:：]\\s*");
    private static final Pattern FIELD_PREFIX = Pattern.compile(
            "^(?:据\\h*)?([^\\s。，：]{2,65}?)(?:项目说明|说明)(?:\\h*\\n\\s*|[，,:：]\\h*)");
    private static final Pattern WEB_ADDRESS = Pattern.compile(
            "(?i)(?:https?|ftp)://[^\\s<>\\\"'，。；、]+|www\\.[^\\s<>\\\"'，。；、]+|"
                    + "(?<![\\p{L}\\p{N}@])(?:[a-z0-9-]+\\.)+(?:com|org|cn|net|gov|edu)(?:\\.[a-z]{2,})?(?:/[^\\s<>\\\"'，。；、]*)?");
    private static final Pattern DOI_TOKEN = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}])10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+");
    private KnowledgeText() {}

    static boolean hasWebAddress(String value) {
        return WEB_ADDRESS.matcher(DOI_TOKEN.matcher(trim(value)).replaceAll("")).find();
    }

    static String withoutWebAddresses(String value) {
        var identifiers = new java.util.ArrayList<String>();
        var matcher = DOI_TOKEN.matcher(trim(value));
        var protectedValue = new StringBuffer();
        while (matcher.find()) {
            String token = "MEDCOLLECTDOI" + identifiers.size() + "TOKEN";
            identifiers.add(matcher.group());
            matcher.appendReplacement(protectedValue, java.util.regex.Matcher.quoteReplacement(token));
        }
        matcher.appendTail(protectedValue);
        String clean = WEB_ADDRESS.matcher(protectedValue).replaceAll("");
        for (int i = 0; i < identifiers.size(); i++) clean = clean.replace("MEDCOLLECTDOI" + i + "TOKEN", identifiers.get(i));
        return clean.replaceAll("[ \\t]{2,}", " ")
                .replaceAll("\\s+([，。；：])", "$1").strip();
    }

    static String sourceLabel(Records.Material material) {
        String publisher = withoutWebAddresses(material.publisher());
        if (!publisher.isBlank()) return limit(publisher, 60);

        String source = trim(material.sourceName());
        String host = source.toLowerCase(Locale.ROOT)
                .replaceFirst("^https?://", "")
                .split("[/:?#]", 2)[0]
                .replaceFirst("^www\\.", "");
        String knownPublisher = switch (host) {
            case "adicon.com.cn" -> "艾迪康医学检验中心";
            case "greatmaster.cn" -> "大家检验集团股份有限公司";
            case "jyk.eraweb.cn" -> "肇庆市第一人民医院检验科";
            default -> "";
        };
        if (!knownPublisher.isBlank()) return knownPublisher;

        String label = withoutWebAddresses(material.sourceName());
        return label.isBlank() ? "医疗文献采集" : limit(label, 60);
    }

    static Separated separate(String summary, Map<String,String> fields, Records.Material material) {
        var notes = new LinkedHashSet<String>();
        var clean = new LinkedHashMap<>(fields);
        trim(fields.get(SOURCE)).lines().filter(line -> !line.isBlank()).forEach(notes::add);
        var paragraphs = new java.util.ArrayList<String>();
        for (String paragraph : trim(summary).replace("\r\n","\n").split("\\n\\h*\\n")) {
            String s = paragraph.strip();
            if (s.startsWith("补充出处：") || s.startsWith("补充出处:")
                    || (s.matches("(?is)^[^。!?！？]{1,80}发表于[^。!?！？]{1,130}[。.]\\s*DOI[\\s:：].*")
                        && !BusinessKnowledge.firstDoi(s).isEmpty() && s.length()<450)) {
                notes.add(s);
                continue;
            }
            var prefix = TITLE_PREFIX.matcher(s);
            if (prefix.find() && (publisher(prefix.group(1), material) || relatedTitle(prefix.group(2), material))) {
                String citation = prefix.group(1) + "《" + prefix.group(2) + "》";
                notes.add(citation);
                s = s.substring(prefix.end()).stripLeading();
                String repeated = prefix.group(1) + "发布的" + prefix.group(2) + "，";
                if (s.startsWith(repeated)) s = s.substring(repeated.length());
            }
            if (!s.isEmpty()) paragraphs.add(s);
        }
        fields.forEach((key,value) -> {
            if (SOURCE.equals(key) || "references".equals(key) || value == null) return;
            var prefix = FIELD_PREFIX.matcher(value.stripLeading());
            if (prefix.find() && publisher(prefix.group(1),material)) {
                notes.add(prefix.group(1) + "项目说明");
                clean.put(key, value.stripLeading().substring(prefix.end()).strip());
            }
        });
        if (!notes.isEmpty()) clean.put(SOURCE, String.join("\n",notes));
        return new Separated(String.join("\n\n",paragraphs),clean);
    }

    private static boolean relatedTitle(String title, Records.Material m) {
        String normalized = titleKey(title);
        return !normalized.isBlank() && titleKey(m.title()).contains(normalized);
    }

    private static String titleKey(String title) {
        return Normalizer.normalize(trim(title), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }
    private static boolean publisher(String name, Records.Material m) {
        return !name.isBlank() && (name.equals(m.publisher()) || name.equals(m.sourceName()) || trim(m.title()).contains(name));
    }

    static String citation(Records.Material m) {
        var parts = new LinkedHashSet<String>();
        for (String s : new String[]{m.authors(), "《" + m.title() + "》", m.publisher(), m.published(), m.externalRef()}) {
            String clean = withoutWebAddresses(s);
            if (!clean.isEmpty() && !"作者".equals(clean) && !"CNKI".equalsIgnoreCase(clean)) parts.add(clean);
        }
        if (trim(m.publisher()).isEmpty() && !withoutWebAddresses(m.sourceName()).isEmpty()) {
            parts.add(withoutWebAddresses(m.sourceName()));
        }
        String doi = BusinessKnowledge.firstDoi(m.externalRef(), m.sourceUrl(), m.fetchedUrl());
        if (!doi.isEmpty() && BusinessKnowledge.firstDoi(m.externalRef()).isEmpty()) parts.add("DOI " + doi);
        return String.join(" · ", parts);
    }

    static String contentCitation(Records.Material material, String note) {
        String citation = citation(material);
        var entries = new LinkedHashSet<String>();
        if (!citation.isBlank()) entries.add(citation);
        for (String line : trim(note).lines().toList()) {
            String clean = withoutWebAddresses(line).replaceFirst("^(?:补充出处|资料来源|来源|出处)[：:]\\s*", "");
            if (clean.isBlank()) continue;
            boolean sameTitle = !trim(material.title()).isBlank() && clean.contains(material.title());
            if (sameTitle && !citation.isBlank()) {
                String remaining = clean.replace(material.title(), "").replaceAll("[《》<>]", " ")
                        .replaceAll("^[\\p{P}\\p{Z}\\s]+|[\\p{P}\\p{Z}\\s]+$", "").strip();
                if (!remaining.isBlank() && !citation.contains(remaining)) entries.add(remaining);
                continue;
            }
            entries.add(clean);
        }
        return String.join(" · ", entries);
    }
}
