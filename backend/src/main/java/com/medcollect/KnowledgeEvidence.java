package com.medcollect;

import static com.medcollect.Support.limit;
import static com.medcollect.Support.trim;

import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

@Component
class KnowledgeEvidence {
    static final String MODEL_PDF_EXCERPT = "MODEL_PDF_EXCERPT";
    static final String REVISION_PDF_PAGES = "REVISION_PDF_PAGES";
    private static final String PARSED_CITATION = "PARSED_CITATION";
    private static final Pattern CITED_PAGES = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])PDF\\h*第?\\h*([1-9]\\d{0,4})(?:\\h*[-–—至～~]\\h*([1-9]\\d{0,4}))?\\h*页");
    private static final int MAX_CITED_PAGES = 20;
    record ModelExcerpt(int generation, int page, String section, String text, boolean ocr, int order) {}
    record RevisionEvidence(String citation, List<Integer> pages, boolean pagesSaved) {}
    record SavedPages(List<Integer> pages) {}

    private final Store store;
    private final ModelService model;

    KnowledgeEvidence(Store store, ModelService model) {
        this.store = store;
        this.model = model;
    }

    void generated(String id, String actor, int generation, List<PdfAnalysis.Excerpt> evidence, boolean pdf) {
        if (evidence.isEmpty()) {
            if (pdf && generation > 1) {
                store.event("KNOWLEDGE",id,MODEL_PDF_EXCERPT,actor,model.write(new ModelExcerpt(generation,0,"","",false,0)));
            }
            return;
        }
        if (evidence.getFirst().page()==0) {
            store.event("KNOWLEDGE",id,"PARSE_EVIDENCE",actor,evidence.getFirst().text());
            return;
        }
        int order = 0;
        for (var excerpt : evidence) {
            String text = excerpt.text().replaceAll("[\\p{Cc}&&[^\\r\\n\\t]]","");
            var citation = new ModelExcerpt(generation,excerpt.page(),excerpt.section(),text,excerpt.ocr(),
                    excerpt.ocr() ? ++order : 0);
            store.event("KNOWLEDGE",id,MODEL_PDF_EXCERPT,actor,model.write(citation));
        }
    }

    void revised(String id, String actor, List<Integer> pages) {
        store.event("KNOWLEDGE",id,REVISION_PDF_PAGES,actor,model.write(new SavedPages(pages)));
    }

    void generatedCitation(String id, String actor, KnowledgeCitations.Suggestion suggestion, KnowledgeText.Separated text) {
        if (suggestion.citation().isBlank() || !suggestion.citation().equals(text.fields().get(KnowledgeText.SOURCE))) return;
        String note = model.write(suggestion);
        if (note.length() <= 1000) store.event("KNOWLEDGE",id,PARSED_CITATION,actor,note);
    }

    KnowledgeCitations.Suggestion parsedCitation(List<Records.Event> events, String currentNote) {
        return events.stream().filter(event -> PARSED_CITATION.equals(event.action()))
                .map(event -> model.read(event.note(),KnowledgeCitations.Suggestion.class))
                .filter(suggestion -> suggestion.citation().equals(currentNote)).findFirst().orElse(null);
    }

    List<ModelExcerpt> modelExcerpts(List<Records.Event> events) {
        var saved = events.stream().filter(event -> MODEL_PDF_EXCERPT.equals(event.action()))
                .map(event -> model.read(event.note(),ModelExcerpt.class)).toList();
        int generation = saved.stream().mapToInt(ModelExcerpt::generation).max().orElse(0);
        if (generation>0) {
            return saved.stream().filter(excerpt -> excerpt.generation()==generation && !excerpt.text().isBlank())
                    .sorted(Comparator.comparingInt(ModelExcerpt::page).thenComparingInt(ModelExcerpt::order)
                            .thenComparing(ModelExcerpt::section)).toList();
        }
        return events.stream().filter(event -> "PARSE_EVIDENCE".equals(event.action()) && !trim(event.note()).isEmpty())
                .limit(1).map(event -> new ModelExcerpt(0,0,"",limit(event.note(),300),false,0)).toList();
    }

    RevisionEvidence revisionEvidence(Records.Material material, String note, List<Records.Event> events) {
        String citation = trim(note);
        if (!material.pdf()) return new RevisionEvidence(citation,List.of(),false);
        var saved = events.stream().filter(event -> REVISION_PDF_PAGES.equals(event.action())).findFirst();
        List<Integer> pages = saved.map(event -> model.read(event.note(),SavedPages.class).pages()).orElseGet(() -> citedPages(citation));
        return new RevisionEvidence(citation,pages,saved.isPresent() || !pages.isEmpty());
    }

    static List<Integer> citedPages(String citation) {
        var matcher = CITED_PAGES.matcher(citation);
        var pages = new TreeSet<Integer>();
        while (matcher.find() && pages.size()<MAX_CITED_PAGES) {
            int first = Integer.parseInt(matcher.group(1));
            int last = matcher.group(2)==null ? first : Integer.parseInt(matcher.group(2));
            if (last < first || last-first >= MAX_CITED_PAGES) continue;
            for (int page=first; page<=last && pages.size()<MAX_CITED_PAGES; page++) pages.add(page);
        }
        return List.copyOf(pages);
    }
}
