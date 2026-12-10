package com.curamatrix.hsm.service;

import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts readable text from supported laboratory template documents (TXT, CSV, TSV, JSON, HTML, DOCX, PDF)
 * without inventing content for unreadable/scanned binaries.
 */
@Component
public class TemplateDocumentExtractor {

    private static final Pattern PDF_LITERAL_STR = Pattern.compile("\\(([^()\\\\]{2,120})\\)\\s*Tj");

    public String extractText(String fileName, String contentType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        String lowerName = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        String lowerCt = contentType != null ? contentType.toLowerCase(Locale.ROOT) : "";

        if (lowerName.endsWith(".docx") || lowerCt.contains("wordprocessingml")) {
            return extractDocxText(bytes);
        }
        if (lowerName.endsWith(".pdf") || lowerCt.contains("pdf")) {
            return extractPdfAsciiStrings(bytes);
        }
        if (lowerCt.startsWith("image/") || lowerName.endsWith(".png")
                || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp")) {
            return ""; // Image OCR handled directly via multimodal AI if configured
        }

        String raw = new String(bytes, StandardCharsets.UTF_8);
        if (lowerName.endsWith(".html") || lowerName.endsWith(".htm") || lowerCt.contains("html")) {
            raw = raw.replaceAll("(?s)<script.*?</script>", " ")
                     .replaceAll("(?s)<style.*?</style>", " ")
                     .replaceAll("<[^>]+>", " ")
                     .replaceAll("[ \\t]+", " ");
        }
        return raw.trim();
    }

    private String extractDocxText(byte[] bytes) {
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
                    dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                    dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                    dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                    Document doc = dbf.newDocumentBuilder().parse(zis);
                    NodeList paragraphs = doc.getElementsByTagName("w:p");
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < paragraphs.getLength(); i++) {
                        String line = paragraphs.item(i).getTextContent();
                        if (line != null && !line.isBlank()) {
                            sb.append(line.trim()).append('\n');
                        }
                    }
                    return sb.toString().trim();
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private String extractPdfAsciiStrings(byte[] bytes) {
        String ascii = new String(bytes, StandardCharsets.ISO_8859_1);
        StringBuilder sb = new StringBuilder();
        Matcher m = PDF_LITERAL_STR.matcher(ascii);
        while (m.find()) {
            String token = m.group(1).trim();
            if (!token.isEmpty()) {
                sb.append(token).append('\n');
            }
        }
        return sb.toString().trim();
    }

    public boolean isBinaryVisualFormat(String fileName, String contentType) {
        String lowerName = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        String lowerCt = contentType != null ? contentType.toLowerCase(Locale.ROOT) : "";
        return lowerCt.contains("pdf") || lowerCt.startsWith("image/")
                || lowerName.endsWith(".pdf") || lowerName.endsWith(".png")
                || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp");
    }
}
