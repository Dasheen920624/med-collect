package com.medcollect;

import static com.medcollect.DocumentReader.MAX_TEXT;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.apache.commons.io.input.BoundedInputStream;
import org.apache.poi.hssf.eventusermodel.AbortableHSSFListener;
import org.apache.poi.hssf.eventusermodel.HSSFEventFactory;
import org.apache.poi.hssf.eventusermodel.HSSFRequest;
import org.apache.poi.hssf.eventusermodel.HSSFUserException;
import org.apache.poi.hssf.record.LabelRecord;
import org.apache.poi.hssf.record.LabelSSTRecord;
import org.apache.poi.hssf.record.NumberRecord;
import org.apache.poi.hssf.record.RKRecord;
import org.apache.poi.hssf.record.Record;
import org.apache.poi.hssf.record.SSTRecord;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

/** Extracts a bounded reading sample while the original remains on disk. */
final class UploadText {
    private static final int SMALL_OFFICE_BYTES = 8 * 1024 * 1024;
    private static final int PART_BYTES = 8 * 1024 * 1024;

    private UploadText() {}

    static boolean useStreaming(Path file, String format, long size) throws IOException {
        if (size > SMALL_OFFICE_BYTES) return true;
        if (!"DOCX".equals(format) && !"XLSX".equals(format)) return false;
        try (var zip = new ZipFile(file.toFile())) {
            long expanded = 0;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                long entry = entries.nextElement().getSize();
                if (entry < 0 || entry > PART_BYTES - expanded) return true;
                expanded += entry;
            }
            return false;
        }
    }

    static String office(Path file, String format) throws IOException {
        if ("XLS".equals(format)) return xls(file);
        if ("DOC".equals(format)) {
            try (var fs = new POIFSFileSystem(file.toFile(), true)) {
                if (!fs.getRoot().hasEntry("WordDocument")) throw new IOException("Missing Word document stream");
            }
            return "";
        }
        try (var zip = new ZipFile(file.toFile())) {
            requirePart(zip, "[Content_Types].xml");
            if ("DOCX".equals(format)) return docx(zip);
            return xlsx(zip);
        }
    }

    private static String docx(ZipFile zip) throws IOException {
        var text = new StringBuilder();
        readXml(zip, requirePart(zip, "word/document.xml"), xml -> {
            while (xml.hasNext() && text.length() < MAX_TEXT) {
                int event = xml.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    switch (xml.getLocalName()) {
                        case "t" -> append(text, xml.getElementText());
                        case "tab" -> text.append('\t');
                        case "br", "cr" -> text.append('\n');
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT && "p".equals(xml.getLocalName())) text.append('\n');
            }
        });
        return text.toString();
    }

    private static String xlsx(ZipFile zip) throws IOException {
        requirePart(zip, "xl/workbook.xml");
        var sheets = zip.stream().filter(e -> e.getName().matches("xl/worksheets/[^/]+\\.xml")).limit(20).toList();
        if (sheets.isEmpty()) throw new IOException("Spreadsheet has no worksheet");
        var strings = sharedStrings(zip);
        var text = new StringBuilder();
        for (var sheet : sheets) {
            if (text.length() >= MAX_TEXT) break;
            readXml(zip, sheet, xml -> {
                String type = "";
                while (xml.hasNext() && text.length() < MAX_TEXT) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        switch (xml.getLocalName()) {
                            case "c" -> type = xml.getAttributeValue(null, "t");
                            case "v" -> append(text, cellText(type, xml.getElementText(), strings));
                            case "t" -> append(text, xml.getElementText());
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        if ("c".equals(xml.getLocalName())) text.append('\t');
                        if ("row".equals(xml.getLocalName())) text.append('\n');
                    }
                }
            });
        }
        return text.toString();
    }

    private static List<String> sharedStrings(ZipFile zip) throws IOException {
        var strings = new ArrayList<String>();
        var shared = zip.getEntry("xl/sharedStrings.xml");
        if (shared == null) return strings;
        readXml(zip, shared, xml -> {
            var value = new StringBuilder();
            int characters = 0;
            while (xml.hasNext() && strings.size() < 50_000 && characters < MAX_TEXT * 4) {
                int event = xml.next();
                if (event == XMLStreamConstants.START_ELEMENT && "t".equals(xml.getLocalName())) {
                    append(value, xml.getElementText());
                } else if (event == XMLStreamConstants.END_ELEMENT && "si".equals(xml.getLocalName())) {
                    strings.add(value.toString());
                    characters += value.length();
                    value.setLength(0);
                }
            }
        });
        return strings;
    }

    private static String cellText(String type, String value, List<String> strings) {
        if ("b".equals(type)) return "1".equals(value) ? "TRUE" : "FALSE";
        if (!"s".equals(type)) return value;
        try {
            int index = Integer.parseInt(value);
            return index >= 0 && index < strings.size() ? strings.get(index) : "";
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private static String xls(Path file) throws IOException {
        var text = new StringBuilder();
        var request = new HSSFRequest();
        request.addListenerForAllRecords(new AbortableHSSFListener() {
            private SSTRecord strings;
            private int row = -1;

            @Override public short abortableProcessRecord(Record record) {
                switch (record) {
                    case SSTRecord table -> strings = table;
                    case LabelSSTRecord cell -> {
                        if (strings != null && cell.getSSTIndex() < strings.getNumUniqueStrings()) {
                            cell(cell.getRow(), strings.getString(cell.getSSTIndex()).getString());
                        }
                    }
                    case LabelRecord cell -> cell(cell.getRow(), cell.getValue());
                    case NumberRecord cell -> cell(cell.getRow(), Double.toString(cell.getValue()));
                    case RKRecord cell -> cell(cell.getRow(), Double.toString(cell.getRKNumber()));
                    default -> { }
                }
                return text.length() >= MAX_TEXT ? (short) 1 : (short) 0;
            }

            private void cell(int nextRow, String value) {
                if (nextRow != row && row >= 0) text.append('\n');
                row = nextRow;
                append(text, value);
                text.append('\t');
            }
        });
        try (var fs = new POIFSFileSystem(file.toFile(), true)) {
            String name = fs.getRoot().hasEntry("Workbook") ? "Workbook" : "Book";
            try (var stream = fs.createDocumentInputStream(name);
                 var prefix = BoundedInputStream.builder().setInputStream(stream).setMaxCount(PART_BYTES).get()) {
                try {
                    new HSSFEventFactory().abortableProcessEvents(request, prefix);
                } catch (RuntimeException | HSSFUserException e) {
                    if (prefix.getCount() < PART_BYTES) throw new IOException("Could not read XLS worksheet", e);
                }
            }
        }
        return text.toString();
    }

    private static ZipEntry requirePart(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) throw new IOException("Missing Office document part: " + name);
        return entry;
    }

    private static void readXml(ZipFile zip, ZipEntry entry, ReadXml reader) throws IOException {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (var part = zip.getInputStream(entry);
             var prefix = BoundedInputStream.builder().setInputStream(part).setMaxCount(PART_BYTES).get()) {
            try {
                var xml = factory.createXMLStreamReader(prefix);
                try { reader.read(xml); }
                finally { xml.close(); }
            } catch (XMLStreamException e) {
                if (entry.getSize() <= PART_BYTES || prefix.getCount() < PART_BYTES) throw new IOException("Invalid Office XML", e);
            }
        }
    }

    private static void append(StringBuilder text, String value) {
        text.append(value, 0, Math.min(value.length(), Math.max(0, MAX_TEXT - text.length())));
    }

    @FunctionalInterface
    private interface ReadXml { void read(XMLStreamReader xml) throws XMLStreamException; }
}
