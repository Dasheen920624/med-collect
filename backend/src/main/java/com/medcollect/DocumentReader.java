package com.medcollect;

import static com.medcollect.Support.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Component;

@Component
class DocumentReader {
    static final int MAX_BYTES = 20 * 1024 * 1024;
    static final long MAX_UPLOAD_BYTES = 3L * 1024 * 1024 * 1024;
    static final String UPLOAD_SIZE_MESSAGE = "单份原件最大 " + MAX_UPLOAD_BYTES / (1024L * 1024 * 1024) + " GB";
    // Originals accepted during the earlier 4 GiB releases remain readable.
    static final long MAX_ARCHIVED_BYTES = 4L * 1024 * 1024 * 1024;
    static final int MAX_TEXT = 180_000;
    private static final Set<String> IMAGES = Set.of("PNG", "JPG", "JPEG", "GIF", "BMP");
    static final Set<String> BUSINESS_FORMATS = Set.of("PDF", "DOC", "DOCX", "PNG", "JPG", "JPEG", "GIF", "BMP");
    private static final int TEXT_PREVIEW_BYTES = 2 * 1024 * 1024;
    private static final Pattern ABSTRACT = Pattern.compile(
            "(?is)(?:^|\\R)\\h*(?:abstract\\b|摘\\h*要)\\h*[:：]?\\s*(.{30,7500}?)(?=\\R\\h*(?:key\\h*words?\\b|关键词|引言|introduction\\b|背景介绍)|\\z)");

    Records.Acquired read(byte[] data, String name, String contentType, String sourceUrl,
                          String fetchedUrl, String sourceName, String givenTitle) {
        return read(data, name, contentType, sourceUrl, fetchedUrl, sourceName, givenTitle, false, false);
    }

    static boolean imageFormat(String format) { return IMAGES.contains(format); }
    static boolean businessFormat(String format) { return BUSINESS_FORMATS.contains(format); }

    static String fileFormat(String name) {
        String lower = trim(name).toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) return "";
        String format = lower.substring(dot + 1).toUpperCase(Locale.ROOT);
        if ("HTM".equals(format)) return "HTML";
        return businessFormat(format) || Set.of("HTML", "TXT", "CSV", "XLS", "XLSX").contains(format) ? format : "";
    }

    private static String uploadFormat(String name, String contentType) {
        String format = fileFormat(name);
        if (!format.isEmpty()) return format;
        String mime = trim(contentType).toLowerCase(Locale.ROOT);
        if (mime.contains("wordprocessingml")) return "DOCX";
        if (mime.contains("spreadsheetml")) return "XLSX";
        if (mime.startsWith("image/")) return mime.substring("image/".length()).split(";", 2)[0].toUpperCase(Locale.ROOT);
        if (mime.startsWith("application/msword")) return "DOC";
        return mime.startsWith("application/vnd.ms-excel") ? "XLS" : "";
    }

    Records.Acquired readUpload(Path file, String name, String contentType, String sourceUrl, String fetchedUrl,
                                String sourceName, String givenTitle) throws IOException {
        String fileName = safeName(name);
        long size = Files.size(file);
        if (size == 0) throw bad("原件文件为空，请重新选择");
        if (size > MAX_UPLOAD_BYTES) throw bad(UPLOAD_SIZE_MESSAGE);
        try (var input = Files.newInputStream(file)) {
            if ("%PDF-".equals(new String(input.readNBytes(5), StandardCharsets.US_ASCII))) {
                return readUploadedPdf(file, fileName, sourceUrl, fetchedUrl, sourceName, givenTitle);
            }
        }
        String format = uploadFormat(fileName, contentType);
        if ("PDF".equals(format)) throw bad("此原件不是可读取的 PDF");
        if (imageFormat(format)) {
            try (var input = new FileImageInputStream(file.toFile())) {
                image(input, format);
            }
            return new Records.Acquired(limit(withDefault(givenTitle, fileName.replaceFirst("\\.[^.]+$", "")), 400),
                    format, fileName, imageType(format), sourceUrl, fetchedUrl, sourceName, null, null, null,
                    null, null, null, null, null, file);
        }
        String media = switch (format) {
            case "DOC" -> "application/msword";
            case "DOCX" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "XLSX" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "XLS" -> "application/vnd.ms-excel";
            default -> null;
        };
        if (media != null && UploadText.useStreaming(file, format, size)) {
            String raw = cleanText(UploadText.office(file, format));
            return new Records.Acquired(limit(withDefault(givenTitle, fileName.replaceFirst("\\.[^.]+$", "")), 400),
                    format, fileName, media, sourceUrl, fetchedUrl, sourceName, null, null, null, null,
                    abstractFrom(raw), raw, null, null, file);
        }
        int prefix = media == null ? TEXT_PREVIEW_BYTES : MAX_BYTES;
        Records.Acquired document;
        try (var input = Files.newInputStream(file)) {
            document = read(input.readNBytes(prefix), fileName, contentType, sourceUrl, fetchedUrl, sourceName, givenTitle, false, size > prefix);
        }
        return new Records.Acquired(document.title(), document.formatCode(), document.fileName(), document.mimeType(),
                sourceUrl, fetchedUrl, sourceName, document.authors(), document.publisher(), document.published(),
                document.externalRef(), document.sourceAbstract(), document.rawText(),
                size <= prefix ? document.bodyHash() : null, null, file);
    }

    private Records.Acquired readUploadedPdf(Path file, String name, String sourceUrl, String fetchedUrl, String sourceName, String givenTitle) {
        String fileName = safeName(name);
        String title = fileName.replaceFirst("(?i)\\.pdf$", "");
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".pdf")) fileName = safeName(fileName + ".pdf");
        String authors = null;
        String summary = null;
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            var info = pdf.getDocumentInformation();
            title = withDefault(info.getTitle(), title);
            authors = info.getAuthor();
            summary = abstractFrom(pdfText(pdf, 4));
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException ignored) {
            // Keep password-protected originals available to reviewers for download.
        } catch (IOException | IllegalArgumentException e) {
            throw bad("PDF 原件无法读取，请核对文件是否完整");
        }
        return new Records.Acquired(limit(withDefault(givenTitle, title), 400), "PDF", fileName, "application/pdf",
                sourceUrl, fetchedUrl, sourceName, authors, null, null, null, summary, null, null, null, file);
    }

    Records.Acquired readDownloaded(byte[] data, String name, String contentType, String sourceUrl,
                                    String fetchedUrl, String sourceName, String linkTitle) {
        String title = CaptureQuality.genericLabel(linkTitle) ? null : linkTitle;
        return read(data, name, contentType, sourceUrl, fetchedUrl, sourceName, title, true, false);
    }

    private Records.Acquired read(byte[] data, String name, String contentType, String sourceUrl,
                                  String fetchedUrl, String sourceName, String givenTitle, boolean preferPageTitle, boolean partial) {
        if (data.length == 0 || data.length > MAX_BYTES) throw bad("文件大小须在 1 字节至 20 MB 之间");
        String fileName = safeName(name);
        String lower = fileName.toLowerCase(Locale.ROOT);
        String mime = trim(contentType).toLowerCase(Locale.ROOT);
        String head = new String(data, 0, Math.min(data.length, 512), StandardCharsets.ISO_8859_1);
        String format;
        String media;
        String title = fileName.replaceFirst("\\.[^.]+$", "");
        String authors = null;
        String publisher = null;
        String published = null;
        String external = null;
        String summary = null;
        String raw = null;
        String bodyHash = null;
        try {
            if (head.startsWith("%PDF-")) {
                format = "PDF";
                media = "application/pdf";
                if (!lower.endsWith(".pdf")) fileName = safeName(fileName + ".pdf");
                try (var pdf = Loader.loadPDF(data)) {
                    var info = pdf.getDocumentInformation();
                    title = withDefault(info.getTitle(), title);
                    authors = info.getAuthor();
                    summary = abstractFrom(pdfText(pdf, 4));
                } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
                    // Keep password-protected originals available for manual review.
                }
            } else if (lower.endsWith(".pdf") || mime.startsWith("application/pdf")) {
                throw bad("该地址或文件没有返回有效的 PDF");
            } else if (imageFormat(uploadFormat(fileName, contentType))) {
                format = uploadFormat(fileName, contentType);
                try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                    image(input, format);
                }
                media = imageType(format);
            } else if (lower.endsWith(".docx") || mime.contains("wordprocessingml")) {
                format = "DOCX";
                media = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                try (var document = new XWPFDocument(new ByteArrayInputStream(data));
                     var extractor = new XWPFWordExtractor(document)) {
                    title = withDefault(document.getProperties().getCoreProperties().getTitle(), title);
                    raw = extractor.getText();
                }
            } else if (lower.endsWith(".doc") || mime.startsWith("application/msword")) {
                format = "DOC";
                media = "application/msword";
                try (var extractor = new WordExtractor(new ByteArrayInputStream(data))) {
                    raw = extractor.getText();
                }
            } else if (lower.endsWith(".xlsx") || lower.endsWith(".xls") || mime.contains("spreadsheetml")
                    || mime.contains("vnd.ms-excel")) {
                format = lower.endsWith(".xls") || mime.contains("vnd.ms-excel") ? "XLS" : "XLSX";
                media = format.equals("XLS") ? "application/vnd.ms-excel"
                        : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                raw = workbookText(data);
            } else if (mime.contains("html") || lower.endsWith(".html") || lower.endsWith(".htm")
                    || head.stripLeading().toLowerCase(Locale.ROOT).matches("(?s)^<(?:!doctype|html|head|body).*")) {
                format = "HTML";
                media = "text/html";
                Document document = html(data, fetchedUrl, contentType);
                if (preferPageTitle) CaptureQuality.requireContentPage(document.title());
                String pageTitle = downloadedPageTitle(document, "");
                if (preferPageTitle) {
                    title = withDefault(pageTitle, withDefault(givenTitle, title));
                    givenTitle = null;
                } else title = withDefault(meta(document, "citation_title"), withDefault(document.title(), title));
                authors = String.join("、", document.select("meta[name=citation_author]").eachAttr("content"));
                publisher = withDefault(meta(document, "citation_journal_title"), meta(document, "og:site_name"));
                published = withDefault(meta(document, "citation_publication_date"), meta(document, "article:published_time"));
                external = meta(document, "citation_doi");
                summary = withDefault(meta(document, "description"), meta(document, "og:description"));
                bodyHash = CaptureIdentity.bodyHash(document, pageTitle);
                document.select("script, style, nav, footer, header, aside, noscript").remove();
                var article = document.selectFirst("article, main, [role=main]");
                var content = article == null ? document.body() : article;
                if (preferPageTitle) content.select("h1,h2,h3,h4,h5,h6,p,li")
                        .forEach(block -> block.before(new TextNode("\n")));
                raw = content.wholeText();
                if (!lower.endsWith(".html") && !lower.endsWith(".htm")) fileName = safeName(fileName + ".html");
            } else if (lower.endsWith(".txt") || lower.endsWith(".csv") || mime.startsWith("text/plain")
                    || mime.startsWith("text/csv")) {
                format = lower.endsWith(".csv") || mime.startsWith("text/csv") ? "CSV" : "TXT";
                media = format.equals("CSV") ? "text/csv" : "text/plain";
                try {
                    var decoder = StandardCharsets.UTF_8.newDecoder();
                    if (partial) {
                        var text = CharBuffer.allocate(Math.min(data.length, MAX_TEXT));
                        var status = decoder.decode(ByteBuffer.wrap(data), text, false);
                        if (status.isError()) status.throwException();
                        raw = text.flip().toString();
                    } else raw = decoder.decode(ByteBuffer.wrap(data)).toString();
                } catch (CharacterCodingException e) {
                    raw = new String(data, Charset.forName("GB18030"));
                }
            } else {
                throw bad("支持 PDF、Word、图片、网页、TXT、CSV、XLS 和 XLSX 原件");
            }
        } catch (IOException | IllegalArgumentException e) {
            throw bad("原件无法读取，请核对文件格式");
        }
        if (!"PDF".equals(format) && trim(summary).isBlank()) summary = abstractFrom(raw);
        return new Records.Acquired(limit(withDefault(givenTitle, title), 400), format, fileName, media,
                sourceUrl, fetchedUrl, sourceName, authors, publisher, published, external, limit(summary, 12000),
                cleanText(raw), bodyHash, data);
    }

    private String cleanText(String raw) {
        return limit(trim(raw).replaceAll("(?m)^[\\t ]+$", "").replaceAll("\\n{3,}", "\n\n"), MAX_TEXT);
    }

    static String imageType(String format) {
        return switch (format) {
            case "JPG", "JPEG" -> "image/jpeg";
            default -> "image/" + format.toLowerCase(Locale.ROOT);
        };
    }

    static boolean imagePreview(Path file, String format) throws IOException {
        return Files.size(file) <= MAX_BYTES && imagePixels(file, format) <= 24_000_000L;
    }

    private static long imagePixels(Path file, String format) throws IOException {
        try (var input = new FileImageInputStream(file.toFile())) {
            return image(input, format);
        }
    }

    private static long image(ImageInputStream input, String format) throws IOException {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) throw new IOException("Unreadable image header");
        var reader = readers.next();
        try {
            String actual = reader.getFormatName().toUpperCase(Locale.ROOT);
            if ("JPG".equals(actual)) actual = "JPEG";
            if (!actual.equals("JPG".equals(format) ? "JPEG" : format)) throw new IOException("Unexpected image format");
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width < 1 || height < 1) throw new IOException("Invalid image dimensions");
            return (long) width * height;
        } finally {
            reader.dispose();
        }
    }

    Document html(byte[] bytes, String url, String contentType) throws IOException {
        String charset = null;
        var match = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([\\w.-]+)").matcher(trim(contentType));
        if (match.find() && Charset.isSupported(match.group(1))) charset = match.group(1);
        return Jsoup.parse(new ByteArrayInputStream(bytes), charset, trim(url));
    }

    String downloadedPageTitle(Document document, String fallback) {
        var heading = document.selectFirst("article h1, main h1, [itemprop=headline], h1");
        String headingText = heading == null ? "" : heading.text();
        return java.util.stream.Stream.of(meta(document, "citation_title"), meta(document, "ArticleTitle"),
                        headingText, meta(document, "og:title"), document.title())
                .filter(value -> !CaptureQuality.genericLabel(value)).findFirst().orElse(fallback);
    }

    String pdfForAnalysis(byte[] data) {
        try (var pdf = Loader.loadPDF(data)) {
            return limit(pdfText(pdf, 40), 42_000);
        } catch (IOException e) {
            return "";
        }
    }

    String pdfForAnalysis(Path file) {
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return limit(pdfText(pdf, 40), 42_000);
        } catch (IOException e) {
            return "";
        }
    }

    static String compactText(String text) {
        return text.replaceAll("(?U)\\s+", "");
    }

    PdfAnalysis.Selection pdfForAnalysis(byte[] data, ParseScope scope) {
        try (var pdf = Loader.loadPDF(data)) {
            return PdfAnalysis.select(pdf,scope);
        } catch (IOException e) {
            return new PdfAnalysis.Selection(java.util.List.of(), scope.names(), java.util.List.of());
        }
    }

    PdfAnalysis.Selection pdfForAnalysis(Path file, ParseScope scope) {
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return PdfAnalysis.select(pdf, scope);
        } catch (IOException e) {
            return new PdfAnalysis.Selection(java.util.List.of(), scope.names(), java.util.List.of());
        }
    }

    KnowledgeCitations.Suggestion pdfCitation(Records.Material material, Path file) {
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return KnowledgeCitations.suggest(material, PdfAnalysis.pages(pdf, false, PdfAnalysis.CITATION_PAGES));
        } catch (IOException e) {
            return KnowledgeCitations.EMPTY;
        }
    }

    String pdfForClassifying(Path file) {
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return limit(PdfAnalysis.pages(pdf, false, 4).stream().map(PdfAnalysis.Page::text)
                    .collect(java.util.stream.Collectors.joining("\n")), 8_000);
        } catch (IOException e) {
            return "";
        }
    }

    int pdfPageCount(Path file) {
        try (var pdf = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return pdf.getNumberOfPages();
        } catch (IOException e) {
            throw bad("无法核对原件的 PDF 页数");
        }
    }

    private String pdfText(org.apache.pdfbox.pdmodel.PDDocument pdf, int pages) throws IOException {
        var stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        stripper.setEndPage(Math.min(pages, pdf.getNumberOfPages()));
        return stripper.getText(pdf);
    }

    private String workbookText(byte[] data) throws IOException {
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(data));
             var text = new StringWriter()) {
            var formatter = new DataFormatter(Locale.ROOT);
            for (var sheet : workbook) {
                text.append(sheet.getSheetName()).append('\n');
                for (var row : sheet) {
                    for (var cell : row) {
                        text.append(formatter.formatCellValue(cell)).append('\t');
                        if (text.getBuffer().length() >= MAX_TEXT) return text.toString();
                    }
                    text.append('\n');
                }
            }
            return text.toString();
        }
    }

    private String abstractFrom(String input) {
        var matcher = ABSTRACT.matcher(trim(input));
        if (matcher.find()) return limit(matcher.group(1).replaceAll("\\s+", " ").strip(), 4500);
        return null;
    }

    private String meta(Document document, String name) {
        var element = document.selectFirst("meta[name=\"" + name + "\"], meta[property=\"" + name + "\"]");
        return element == null ? "" : element.attr("content");
    }

    static String safeName(String input) {
        String fileName = trim(input).replace('\\', '/');
        fileName = fileName.substring(fileName.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "");
        if (fileName.length() <= 240) return withDefault(fileName, "original");
        int extension = fileName.lastIndexOf('.');
        String suffix = extension >= fileName.length() - 10 && extension >= 0 ? fileName.substring(extension) : "";
        return limit(fileName, 240 - suffix.length()) + suffix;
    }

    static String nameFrom(URI uri) {
        return uri.getPath().isBlank() || uri.getPath().endsWith("/") ? uri.getHost() : safeName(uri.getPath());
    }

    static String withDefault(String value, String fallback) {
        return trim(value).isBlank() ? fallback : value.strip();
    }
}
