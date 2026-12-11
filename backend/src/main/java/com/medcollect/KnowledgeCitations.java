package com.medcollect;

import static com.medcollect.Support.trim;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class KnowledgeCitations {
    record Suggestion(String citation, int pdfPage) {}
    static final Suggestion EMPTY = new Suggestion("", 0);

    private static final Pattern MASTHEAD = Pattern.compile(
            "(?m)(?:^|《)\\h*([\\p{IsHan}]{2,25}?(?:杂志|学报|公报))》?\\h*(?=\\d{4}\\h*年|第\\h*\\d|$)");
    private static final Pattern BYLINE = Pattern.compile(
            "^\\s*[》）)]?\\s*([\\p{IsHan}]{2,18}?(?:学会|医师协会)(?:[\\p{IsHan}]{1,16}?(?:分会|委员会))?)");
    private static final Pattern REFERENCES = Pattern.compile("(?im)^\\s*(?:参考文献|references)\\s*[:：]?\\s*$");
    private static final Pattern LABELED_DOI = Pattern.compile(
            "(?i)(?<![a-z0-9])D?OI\\s*[:=]?\\s*(10\\.\\d{4,9}/[-._;()/:a-z0-9]+)");

    private KnowledgeCitations() {}

    static Suggestion suggest(Records.Material material, List<PdfAnalysis.Page> pages) {
        String title = trim(material.title());
        if (title.length() > 240 || title.contains("\n") || title.contains("\r") || title.contains("《") || title.contains("》")
                || KnowledgeText.commercial(title) || KnowledgeText.collectorNote(title) || KnowledgeText.hasWebAddress(title)) {
            return EMPTY;
        }
        String authority = KnowledgeText.originalAuthority(material);
        String doi = BusinessKnowledge.firstDoi(material.externalRef(), material.sourceUrl(), material.fetchedUrl());
        String url = trim(material.sourceUrl());
        if (!authority.isEmpty() && !title.isBlank()) {
            if (!doi.isEmpty()) return new Suggestion(authority + "《" + title + "》 DOI " + doi, 0);
            if (url.matches("(?i)^https?://\\S+$") && (url.equals(material.fetchedUrl()) || !trim(material.publisher()).isEmpty())) {
                return new Suggestion(authority + "《" + title + "》 " + url, 0);
            }
        }
        String key = KnowledgeText.titleKey(title);
        if (key.length() < 5 || pages.isEmpty()) return EMPTY;
        Pattern titlePattern = Pattern.compile(key.codePoints().mapToObj(c -> Pattern.quote(Character.toString(c)))
                .collect(Collectors.joining("[\\s\\p{P}]{0,4}")), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        for (var page : pages) {
            String front = Normalizer.normalize(page.text(), Normalizer.Form.NFKC)
                    .replaceAll("(?<=\\p{IsHan})\\h+(?=\\p{IsHan})", "");
            var references = REFERENCES.matcher(front);
            if (references.find()) front = front.substring(0, references.start());
            var heading = titlePattern.matcher(front);
            if (!heading.find() || heading.start() > 1000) continue;
            String imprints = front.replaceAll("(?<=[a-zA-Z0-9])\\h*([./-])\\h*(?=[a-zA-Z0-9])", "$1");
            var identifiers = LABELED_DOI.matcher(imprints).results().map(m -> BusinessKnowledge.firstDoi(m.group(1)))
                    .filter(id -> !id.isEmpty()).distinct().toList();
            if (identifiers.size() != 1 || (!doi.isEmpty() && !doi.equals(identifiers.getFirst()))) continue;

            String publisher = authority;
            if (publisher.isEmpty()) {
                var journal = MASTHEAD.matcher(front.substring(0, heading.start()));
                var authors = BYLINE.matcher(front.substring(heading.end()));
                if (journal.find()) publisher = journal.group(1);
                else if (authors.find()) publisher = authors.group(1);
            }
            if (KnowledgeText.authority(publisher)) {
                return new Suggestion(publisher + "《" + title + "》 DOI " + identifiers.getFirst(), page.number());
            }
        }
        return EMPTY;
    }
}
