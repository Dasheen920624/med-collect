package com.medcollect;

import static com.medcollect.Support.limit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class PdfOcr {
    private static final Logger log = LoggerFactory.getLogger(PdfOcr.class);
    private static final int PAGE_TEXT_LIMIT = 16_000;
    private static final int MAX_CACHED_PAGES = 256;
    private static final int SPARSE_TEXT_LETTERS = 64;
    private static final Duration PAGE_TIMEOUT = Duration.ofSeconds(35);
    // The background parse lease also needs time for the model calls after OCR finishes.
    private static final Duration DOCUMENT_BUDGET = Duration.ofMinutes(20);
    private final String executable;
    private final String languages;
    private final Semaphore renderSlots = new Semaphore(2);
    private final Map<CacheKey,String> cache = new LinkedHashMap<>(32, .75f, true);

    private record CacheKey(String fingerprint, int page) {}

    PdfOcr(@Value("${medcollect.pdf-ocr-command}") String executable,
           @Value("${medcollect.pdf-ocr-languages}") String languages) {
        this.executable = executable;
        this.languages = languages;
    }

    PdfAnalysis.Selection forAnalysis(Path original, String fingerprint, ParseScope scope) {
        try (var pdf = Loader.loadPDF(original.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            var pages = readPages(pdf, fingerprint, scope.target() == null ? 40 : pdf.getNumberOfPages());
            return PdfAnalysis.select(pdf, scope, pages);
        } catch (InvalidPasswordException e) {
            return new PdfAnalysis.Selection(List.of(), scope.names(), List.of());
        } catch (IOException e) {
            throw unreadable(e);
        }
    }

    String text(Path original, String fingerprint, int maxPages, int maxChars) {
        try (var pdf = Loader.loadPDF(original.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return limit(readPages(pdf, fingerprint, maxPages).stream().map(PdfAnalysis.Page::text)
                    .collect(Collectors.joining("\n")), maxChars);
        } catch (InvalidPasswordException e) {
            return "";
        } catch (IOException e) {
            throw unreadable(e);
        }
    }

    List<PdfAnalysis.Page> readPages(PDDocument pdf, String fingerprint, int maxPages) throws IOException {
        var pages = PdfAnalysis.pages(pdf, false, maxPages);
        var renderer = new PDFRenderer(pdf);
        renderer.setSubsamplingAllowed(true);
        var results = new ArrayList<PdfAnalysis.Page>(pages.size());
        long deadline = System.nanoTime() + DOCUMENT_BUDGET.toNanos();
        for (var page : pages) {
            var source = pdf.getPage(page.number() - 1);
            PdfAnalysis.Page result = page;
            if (needsRecognition(source, page.text())) {
                String recognized = recognize(renderer, source, new CacheKey(fingerprint, page.number()), deadline);
                if (letters(recognized) > letters(page.text())) {
                    result = new PdfAnalysis.Page(page.number(), recognized, true);
                }
            }
            results.add(result);
        }
        return results;
    }

    static boolean needsRecognition(PDPage page, String text) {
        long available = letters(text);
        var resources = page.getResources();
        return page.hasContents() && (available == 0 || (available < SPARSE_TEXT_LETTERS && resources != null
                && resources.getXObjectNames().iterator().hasNext()));
    }

    private static long letters(String text) {
        return text.codePoints().filter(Character::isLetter).limit(SPARSE_TEXT_LETTERS).count();
    }

    private String recognize(PDFRenderer renderer, PDPage page, CacheKey key, long deadline) {
        synchronized (cache) {
            String existing = cache.get(key);
            if (existing != null) return existing;
        }
        try {
            if (!renderSlots.tryAcquire(10, TimeUnit.SECONDS)) {
                throw failure("扫描件识别任务较多，请稍后重试", null);
            }
            try {
                if (System.nanoTime() >= deadline) {
                    throw failure("扫描件识别耗时过长，请按章节拆分原件后再解析", null);
                }
                String text = run(renderer, page, key.page());
                synchronized (cache) {
                    cache.put(key, text);
                    if (cache.size() > MAX_CACHED_PAGES) cache.remove(cache.keySet().iterator().next());
                }
                return text;
            } finally {
                renderSlots.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure("扫描件识别已中断，可以重试", e);
        } catch (IOException e) {
            throw failure("无法运行扫描件识别，请检查 OCR 程序和语言包", e);
        }
    }

    private String run(PDFRenderer renderer, PDPage page, int pageNumber) throws IOException, InterruptedException {
        var bounds = page.getCropBox();
        float longest = Math.max(bounds.getWidth(), bounds.getHeight());
        if (!Float.isFinite(longest) || bounds.getWidth() <= 0 || bounds.getHeight() <= 0) {
            throw Support.bad("PDF 第 " + pageNumber + " 页的页面尺寸无效");
        }
        Path directory = Files.createTempDirectory("medcollect-ocr-");
        Path image = directory.resolve("page.png");
        Path output = directory.resolve("recognized.txt");
        Process process = null;
        try {
            float scale = Math.min(300f / 72, 3600f / longest);
            var rendered = renderer.renderImage(pageNumber - 1, scale, ImageType.GRAY);
            try {
                if (!ImageIO.write(rendered, "png", image.toFile())) throw new IOException("PNG writer unavailable");
            } finally {
                rendered.flush();
            }
            var command = new ProcessBuilder(executable, image.toString(), "stdout", "-l", languages,
                    // Automatic segmentation preserves reading order across columns.
                    "--psm", "3", "--dpi", Integer.toString(Math.round(scale * 72)))
                    .directory(directory.toFile()).redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            command.environment().put("OMP_THREAD_LIMIT", "1");
            process = command.start();
            if (!process.waitFor(PAGE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw failure("PDF 第 " + pageNumber + " 页 OCR 超时，请重试或补录摘要", null);
            }
            if (process.exitValue() != 0) {
                log.warn("Tesseract failed on PDF page {} with exit code {}", pageNumber, process.exitValue());
                throw failure("PDF 第 " + pageNumber + " 页 OCR 失败，请检查识别语言包或原文质量", null);
            }
            return limit(Files.readString(output, StandardCharsets.UTF_8).strip(), PAGE_TEXT_LIMIT);
        } finally {
            stop(process);
            removeTemporary(image, output, directory);
        }
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroyForcibly();
        try {
            process.waitFor(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void removeTemporary(Path image, Path output, Path directory) {
        try {
            Files.deleteIfExists(image);
            Files.deleteIfExists(output);
            Files.deleteIfExists(directory);
        } catch (IOException e) {
            log.warn("Could not remove temporary OCR files", e);
        }
    }

    private static ResponseStatusException unreadable(IOException cause) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "暂时无法解析 PDF 原件，请核对文件是否完整", cause);
    }

    private static ResponseStatusException failure(String message, Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message, cause);
    }
}
