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
                    + "(?:mailto:)?[a-z0-9._%+\\-]+@(?:[a-z0-9-]+\\.)+[a-z]{2,63}\\b|"
                    + "(?<![\\p{L}\\p{N}@])(?:[a-z0-9-]+\\.)+(?:com|org|cn|net|gov|edu)(?:\\.[a-z]{2,})?(?:/[^\\s<>\\\"'，。；、]*)?");
    private static final Pattern DOI_TOKEN = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}])10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+");
    private static final Pattern COMMERCIAL = Pattern.compile(
            "(?i)公司|企业|艾迪康|大家检验|金域(?:医学|检验)|迪安诊断|凯普生物|华大(?:基因|智造)|贝瑞基因|博奥生物"
                    + "|罗氏|雅培|西门子|迈瑞|岛津|赛默飞|贝克曼|希森美康|欧蒙|强生|赛科希德|万孚|安图生物"
                    + "|\\b(?:Adicon|Greatmaster|Kingmed|Roche|Abbott|Siemens|Beckman|Thermo\\s+Fisher|Illumina"
                    + "|Corp(?:oration)?|Incorporated|Ltd|Inc|GmbH|LLC)\\b");
    private static final Pattern COLLECTOR_NOTE = Pattern.compile(
            "(?i)来源于知识自动采集|(?:医疗文献|知识)采集(?:系统)?|(?:自动|本次|人工)采集|同步(?:标识|批次|任务)"
                    + "|\\[(?:MC|MC-UPDATE):[a-f0-9-]{36}\\]");
    private static final Pattern AUTHORITY_LABEL = Pattern.compile(
            "(?i)卫生健康(?:委|局)|卫生部|疾控(?:局|中心)|疾病预防控制中心|中医药(?:管理局|局)|国家(?:药品监督管理局|标准化管理委员会)"
                    + "|卫生健康标准委员会|学(?:会|组|协会)|医师协会|(?:医学|医药|康复|医科|医药学|医学院|大学)[^《》]{0,42}医院"
                    + "|医院(?:检验科|影像科|眼科|放射科|医学检验科)?(?:$|等)|大学|学院|研究院|研究所|临床医学研究中心"
                    + "|国家[^《》]{0,45}(?:医学|医疗)质量控制中心"
                    + "|杂志|学报|公报|专家共识工作组|(?:中国)?专家(?:组|委员会)|编写组|专业委员会|中华医学电子音像出版社"
                    + "|影像研究与医学应用|中国医疗设备|疾病预防与控制|检验医学$|黑龙江医药科学$|标记免疫分析与临床|\\b(?:Journal|Annals)\\s+of\\b");
    private static final Pattern AUTHORITY_CITATION = Pattern.compile("^([^《》\\n]{2,100})《([^《》\\n]{3,240})》");
    private static final Pattern MACHINE_AUTHOR = Pattern.compile("(?i)^(?:gpp|administrator|admin|user|作者|cnki|unknown|未署名)$");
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
        if (!authority(publisher) && !commercial(publisher)) {
            String recorded = fetchedAuthority(material.fetchedUrl());
            if (!recorded.isEmpty()) return recorded;
        }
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
        return label.isBlank() ? "" : limit(label, 60);
    }

    private static String fetchedAuthority(String url) {
        if (trim(url).isEmpty()) return "";
        try {
            var host = Support.httpUri(url).getHost().toLowerCase(Locale.ROOT);
            return switch (host) {
                case "www.nhc.gov.cn", "wsbz.nhc.gov.cn" -> "国家卫生健康委员会";
                case "www.nmpa.gov.cn" -> "国家药品监督管理局";
                case "www.chinacdc.cn" -> "中国疾病预防控制中心";
                case "chinanm.cma.org.cn" -> "中华医学会核医学分会";
                default -> "";
            };
        } catch (org.springframework.web.server.ResponseStatusException e) {
            return "";
        }
    }

    static boolean commercial(String value) { return COMMERCIAL.matcher(trim(value)).find(); }

    static boolean collectorNote(String value) { return COLLECTOR_NOTE.matcher(trim(value)).find(); }

    static boolean authority(String value) {
        String clean = trim(value);
        return !clean.isBlank() && !hasWebAddress(clean) && !commercial(clean) && !collectorNote(clean)
                && AUTHORITY_LABEL.matcher(clean).find();
    }

    static String businessSource(Records.Material material, String note) {
        String publisher = originalAuthority(material);
        if (!publisher.isBlank()) return publisher;
        return authorityCitations(note).stream().map(AUTHORITY_CITATION::matcher)
                .filter(java.util.regex.Matcher::find).map(match -> limit(match.group(1).strip(), 60)).findFirst().orElse("");
    }

    static String businessCitation(Records.Material material, String note) {
        String publisher = businessSource(material, note);
        if (publisher.isBlank()) return "";
        String explicit = trim(note);
        var formal = AUTHORITY_CITATION.matcher(explicit);
        if (!trim(material.sourceUrl()).isBlank() && publisher.equals(material.publisher()) && !explicit.contains("\n")
                && !explicit.contains("\r") && formal.find() && publisher.equals(formal.group(1))
                && !hasWebAddress(explicit) && !collectorNote(explicit) && !commercial(explicit)) return explicit;
        if (originalAuthority(material).isBlank()) {
            return String.join(" · ", authorityCitations(note));
        }
        return cleanCitation(contentCitation(material, note));
    }

    private static String originalAuthority(Records.Material material) {
        String publisher = sourceLabel(material);
        if (authority(publisher)) return publisher;
        String registered = withoutWebAddresses(material.sourceName());
        return !commercial(publisher) && authority(registered) ? limit(registered, 60) : "";
    }

    private static java.util.List<String> authorityCitations(String note) {
        return trim(note).lines().map(line -> line.replaceFirst("^(?:补充出处|资料来源|来源|出处)[：:]\\s*", "").strip())
                .filter(line -> hasWebAddress(line) || DOI_TOKEN.matcher(line).find())
                .map(KnowledgeText::withoutWebAddresses).filter(line -> !commercial(line) && !collectorNote(line))
                .filter(line -> {
                    var match = AUTHORITY_CITATION.matcher(line);
                    return match.find() && authority(match.group(1));
                }).distinct().toList();
    }

    static String cleanCitation(String value) {
        return java.util.Arrays.stream(trim(value).split("\\s+·\\s+|\\R"))
                .map(KnowledgeText::withoutWebAddresses).filter(text -> !text.isBlank() && !commercial(text)
                        && !collectorNote(text) && !MACHINE_AUTHOR.matcher(text).matches())
                .distinct().collect(java.util.stream.Collectors.joining(" · "));
    }

    static String cleanRemark(String value) {
        String remark = trim(value).replaceFirst("^来源于知识自动采集\\s*", "");
        boolean hasSyncMarker = !remark.equals(trim(value)) || remark.matches("(?is).*\\[MC(?:-UPDATE)?:[a-f0-9-]{36}].*");
        if (hasSyncMarker) {
            remark = remark.replaceAll("(?i)\\s*\\[MC(?:-UPDATE)?:[a-f0-9-]{36}]", "")
                    .replaceAll("(?i)\\s*DOI[:：]\\s*10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+", "").strip();
        }
        return commercial(remark) || collectorNote(remark) ? "" : withoutWebAddresses(remark);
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
        String recorded = fetchedAuthority(m.fetchedUrl());
        if (!recorded.isEmpty() && sourceLabel(m).equals(recorded)) parts.add(recorded);
        String doi = BusinessKnowledge.firstDoi(m.externalRef(), m.sourceUrl(), m.fetchedUrl());
        if (!doi.isEmpty() && BusinessKnowledge.firstDoi(m.externalRef()).isEmpty()) parts.add("DOI " + doi);
        return String.join(" · ", parts);
    }

    static String contentCitation(Records.Material material, String note) {
        String citation = citation(material);
        String materialTitle = trim(material.title());
        String citedTitle = sourceLabel(material) + "《" + materialTitle + "》";
        var entries = new LinkedHashSet<String>();
        if (!citation.isBlank()) entries.add(citation);
        for (String line : trim(note).lines().toList()) {
            String clean = withoutWebAddresses(line).replaceFirst("^(?:补充出处|资料来源|来源|出处)[：:]\\s*", "");
            if (clean.isBlank()) continue;
            boolean sameTitle = !materialTitle.isBlank() && clean.contains(materialTitle);
            if (sameTitle && !citation.isBlank()) {
                String remaining = (clean.startsWith(citedTitle) ? clean.substring(citedTitle.length())
                        : clean.replace(materialTitle, "")).replaceAll("[《》<>]", " ")
                        .replaceAll("^[\\p{P}\\p{Z}\\s]+|[\\p{P}\\p{Z}\\s]+$", "").strip();
                if (!remaining.isBlank() && !citation.contains(remaining)) entries.add(remaining);
                continue;
            }
            entries.add(clean);
        }
        return String.join(" · ", entries);
    }
}
