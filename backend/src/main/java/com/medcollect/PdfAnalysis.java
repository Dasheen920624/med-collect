package com.medcollect;

import static com.medcollect.Support.limit;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/** Finds sections before ranking short extracts, with the original page number attached. */
final class PdfAnalysis {
    private static final Pattern HEADING = Pattern.compile(
            "^\\h*(\\d{1,2}(?:\\.\\d{1,2}){1,5}|\\d{1,2}(?=[、.]|\\h{2,}))[、.]?\\h+([^。，；!?！？\\[\\]]{1,54})\\h*$");
    private static final Pattern TABLE = Pattern.compile("(?iu)^\\h*(?:表|table\\h+)\\h*\\d+\\h*[^。！？]{2,115}$");
    private static final Pattern FIGURE = Pattern.compile("(?iu)^\\h*(?:图|fig(?:ure)?\\.?\\h+)\\h*\\d+\\h*.+$");
    private static final Pattern TABLE_GROUP = Pattern.compile(
            "^(?:[\\p{IsHan}]{2,22}(?:病|病变|综合征|疾病|人群)|[A-Z][A-Z0-9-]{1,11})[：:]?$");
    private static final Pattern HEADER = Pattern.compile("(?i)(?:Serial No\\.|Vol\\. \\d.*No\\.|^\\h*\\d+\\h*$)");
    private static final String ABBREVIATION = "([A-Z][A-Za-z0-9-]{1,11})";

    record Excerpt(int page, String section, String text, boolean direct, boolean ocr) {
        Excerpt(int page, String section, String text, boolean direct) {
            this(page, section, text, direct, false);
        }
    }
    record Selection(List<Excerpt> excerpts, List<String> aliases, List<Page> frontPages) {}
    record Page(int number, String text, boolean ocr) {
        Page(int number, String text) { this(number,text,false); }
    }
    static final int CITATION_PAGES = 2;
    private record Section(int page, List<String> path, String text) {
        String heading() { return path.isEmpty() ? "" : path.getLast(); }
    }
    private record Ranked(Excerpt excerpt, int score, int order) {}

    static String compact(String text) {
        return DocumentReader.compactText(text).toLowerCase(Locale.ROOT);
    }

    static Selection select(PDDocument pdf, ParseScope scope) throws IOException {
        return select(pdf, scope, pages(pdf, false, scope.target() == null ? 40 : pdf.getNumberOfPages()));
    }

    static Selection select(PDDocument pdf, ParseScope scope, List<Page> pages) throws IOException {
        Map<Integer,Page> recognized = pages.stream().filter(Page::ocr)
                .collect(Collectors.toMap(Page::number, Function.identity()));
        List<String> names = names(scope, pages);
        Pattern target = target(names);
        List<Ranked> candidates = new ArrayList<>();
        if (scope.hasClassFocus()) {
            for (Section section : sections(pages, scope)) {
                boolean relevantHeading = scope.matchesClass(section.heading());
                boolean owned = section.path().stream().anyMatch(heading -> matches(target, heading));
                boolean mentioned = matches(target, section.text());
                if (relevantHeading && owned) {
                    rank(candidates,section,100,5,true);
                } else if (relevantHeading && mentioned) {
                    rank(candidates,section,70,4,true);
                } else if (relevantHeading && List.of("1005","1006").contains(scope.classCode())) {
                    rank(candidates,section,35,3,false);
                }
            }
            boolean hasOwnedSection = candidates.stream().anyMatch(row -> row.score()==100);
            if (hasOwnedSection) candidates.removeIf(row -> row.score()==70);
            for (Page page : pages(pdf, true, pdf.getNumberOfPages())) {
                addTables(candidates,recognized.getOrDefault(page.number(),page),scope,target,hasOwnedSection);
            }
            if (List.of("1005","1006").contains(scope.classCode()) && candidates.stream().anyMatch(row -> row.score()>=115)) {
                candidates.replaceAll(row -> row.score()==70
                        ? new Ranked(new Excerpt(row.excerpt().page(),row.excerpt().section(),row.excerpt().text(),false),row.score(),row.order())
                        : row);
            }
            if (candidates.stream().noneMatch(row -> row.excerpt().direct())) {
                candidates.clear();
                for (Page page : pages) {
                    for (String text : ModelService.evidencePassages(page.text())) {
                        if (matches(target,text) && scope.matchesClass(text)) {
                            rank(candidates,new Section(page.number(),List.of(),text),50,1,true);
                        }
                    }
                }
            }
        } else if (target == null) {
            // Keep a bounded whole-document sample without detaching text from its PDF page.
            for (Page page : pages) {
                rank(candidates,new Section(page.number(),List.of(),page.text()),0,140,true);
                if (candidates.size() >= 140) break;
            }
        } else {
            for (Page page : pages) {
                int score = matches(target,page.text()) ? 100 : 0;
                if (score != 0 || page.number() <= 8) {
                    rank(candidates,new Section(page.number(),List.of(),page.text()),score,8,score!=0);
                }
            }
        }
        List<Excerpt> excerpts = candidates.stream()
                .sorted(Comparator.comparingInt(Ranked::score).reversed().thenComparingInt(Ranked::order))
                .limit(scope.hasClassFocus() ? 28 : target == null ? 140 : 120)
                .sorted(Comparator.comparingInt((Ranked row) -> row.excerpt().page()).thenComparingInt(Ranked::order))
                .map(Ranked::excerpt)
                .map(excerpt -> recognized.containsKey(excerpt.page())
                        ? new Excerpt(excerpt.page(),excerpt.section(),excerpt.text(),excerpt.direct(),true) : excerpt)
                .distinct().toList();
        return new Selection(excerpts,names,pages.stream().limit(CITATION_PAGES).toList());
    }

    static List<Page> pages(PDDocument pdf, boolean sorted, int maxPages) throws IOException {
        var pages = new ArrayList<Page>();
        var stripper = new PDFTextStripper() {
            @Override protected void writePage() throws IOException {
                var destination = output;
                var text = new StringWriter();
                output = text;
                try { super.writePage(); } finally { output = destination; }
                pages.add(new Page(getCurrentPageNo(),limit(text.toString(),16000)));
            }
        };
        stripper.setSortByPosition(sorted);
        stripper.setEndPage(Math.min(pdf.getNumberOfPages(),maxPages));
        stripper.writeText(pdf,java.io.Writer.nullWriter());
        return pages;
    }

    private static List<String> names(ParseScope scope, List<Page> pages) {
        var names = new LinkedHashSet<>(scope.names());
        if (names.isEmpty() || !"icd10Ids".equals(scope.relation())) return List.copyOf(names);
        String name = String.join("|",names.stream().filter(s -> s.contains(" ") || s.codePoints().anyMatch(c ->
                Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)).map(Pattern::quote).toList());
        if (name.isEmpty()) return List.copyOf(names);
        var declaration = Pattern.compile("(?:"
                + "(?:" + name + ")\\s*[（(]\\s*(?:[a-zA-Z][a-zA-Z\\s-]{3,85}\\s*[,，]\\s*)?"
                + ABBREVIATION + "\\s*[）)]|(?<![A-Za-z0-9])" + ABBREVIATION + "\\s*[：:]\\s*(?:" + name + "))");
        for (Page page : pages) {
            var found = declaration.matcher(page.text());
            while (found.find() && names.size()<12) names.add(found.group(1)==null ? found.group(2) : found.group(1));
        }
        return List.copyOf(names);
    }

    private static Pattern target(List<String> names) {
        if (names.isEmpty()) return null;
        var alternatives = names.stream().map(name -> {
            if (name.matches("[A-Za-z][A-Za-z0-9-]{1,11}")) {
                return "(?<![A-Za-z0-9])"+Pattern.quote(name)+"(?![A-Za-z0-9])";
            }
            return String.join("\\s*",java.util.Arrays.stream(name.split("\\s+")).map(Pattern::quote).toList());
        }).toList();
        return Pattern.compile(String.join("|",alternatives),Pattern.CASE_INSENSITIVE);
    }

    private static boolean matches(Pattern target, String text) {
        return target != null && (target.matcher(text).find()
                || target.matcher(text.replaceAll("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})", "")).find());
    }

    private static List<Section> sections(List<Page> pages, ParseScope scope) {
        var sections = new ArrayList<Section>();
        var outline = new LinkedHashMap<String,String>();
        for (Page page : pages) {
            var text = new StringBuilder();
            boolean table = false;
            for (String rawLine : page.text().split("\\R")) {
                String line = rawLine.strip();
                if (line.isEmpty() || HEADER.matcher(line).find()) continue;
                var numbered = HEADING.matcher(line);
                if (numbered.matches()) {
                    append(sections,page.number(),outline,text);
                    String number = numbered.group(1);
                    outline.keySet().removeIf(key -> !number.startsWith(key+"."));
                    outline.put(number,line);
                    table = false;
                } else if (TABLE.matcher(line).matches() || FIGURE.matcher(line).matches()) {
                    append(sections,page.number(),outline,text);
                    table = true;
                } else if (scope.isStandaloneHeading(line)) {
                    append(sections,page.number(),outline,text);
                    outline.entrySet().removeIf(entry -> entry.getKey().isEmpty());
                    outline.put("",line);
                    table = false;
                } else if (!table) {
                    text.append(line).append('\n');
                }
            }
            append(sections,page.number(),outline,text);
        }
        return sections;
    }

    private static void append(List<Section> sections, int page, LinkedHashMap<String,String> outline, StringBuilder text) {
        if (text.length()>0) {
            sections.add(new Section(page,List.copyOf(outline.values()),text.toString()));
            text.setLength(0);
        }
    }

    private static void addTables(List<Ranked> hits, Page page, ParseScope scope, Pattern target, boolean hasOwnedSection) {
        String caption = "";
        var rows = new StringBuilder();
        for (String rawLine : page.text().split("\\R")) {
            String line = rawLine.strip();
            boolean heading = HEADING.matcher(line).matches();
            if (heading || TABLE.matcher(line).matches()) {
                tableRows(hits,page.number(),caption,rows.toString(),target);
                rows.setLength(0);
                caption = !heading && scope.matchesClass(line)
                        && (!hasOwnedSection || !"1001".equals(scope.classCode()) || isDiagnosticTable(line,target)) ? line : "";
            } else if (!caption.isBlank() && !line.startsWith("注：") && !line.startsWith("注:")) {
                rows.append(line).append('\n');
            } else if (line.startsWith("注：") || line.startsWith("注:")) {
                tableRows(hits,page.number(),caption,rows.toString(),target);
                rows.setLength(0);
                caption = "";
            }
        }
        tableRows(hits,page.number(),caption,rows.toString(),target);
    }

    private static boolean isDiagnosticTable(String caption, Pattern target) {
        String text = compact(caption);
        return matches(target,caption) && (text.contains("诊断") || text.contains("鉴别") || text.contains("diagnos"));
    }

    private static void tableRows(List<Ranked> hits, int page, String caption, String rows, Pattern target) {
        if (caption.isBlank() || rows.isBlank()) return;
        var group = new StringBuilder();
        boolean groups = false;
        boolean selected = false;
        for (String line : rows.split("\\R")) {
            if (TABLE_GROUP.matcher(DocumentReader.compactText(line)).matches()
                    || target.matcher(line.replaceFirst("[：:]$", "")).matches()) {
                if (selected) rank(hits,new Section(page,List.of(caption),group.toString()),130,5,true);
                groups = true;
                selected = matches(target,line);
                group.setLength(0);
            }
            if (selected) group.append(line).append('\n');
        }
        if (selected) rank(hits,new Section(page,List.of(caption),group.toString()),130,5,true);
        if (!groups) {
            for (String line : rows.split("\\R")) {
                if (matches(target,line)) rank(hits,new Section(page,List.of(caption),line),115,1,true);
            }
        }
    }

    private static void rank(List<Ranked> hits, Section section, int score, int count, boolean direct) {
        for (String passage : ModelService.evidencePassages(section.text()).stream().limit(count).toList()) {
            hits.add(new Ranked(new Excerpt(section.page(),limit(section.heading(),100),passage,direct),score,hits.size()));
        }
    }
}
