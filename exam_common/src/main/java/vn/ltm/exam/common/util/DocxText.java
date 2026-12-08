package vn.ltm.exam.common.util;

import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Lấy văn bản thuần từ file Word (.docx) mà KHÔNG cần thư viện ngoài:
 * .docx là file zip, nội dung nằm trong word/document.xml (mỗi đoạn = thẻ w:p, chữ = thẻ w:t).
 */
public final class DocxText {
    /** Chặn "zip bomb": phần document.xml giải nén tối đa 100 MB. */
    private static final long MAX_XML_BYTES = 100L * 1024 * 1024;

    private DocxText() { }

    public static String extract(Path file) throws IOException {
        return extract(Files.readAllBytes(file));
    }

    public static String extract(byte[] docx) throws IOException {
        byte[] xml = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.getName().equals("word/document.xml")) {
                    xml = readLimited(zip);
                    break;
                }
            }
        }
        if (xml == null) throw new IOException("Không phải file .docx hợp lệ (thiếu word/document.xml)");
        try {
            return paragraphs(parse(xml));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Không đọc được nội dung file Word: " + e.getMessage(), e);
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_XML_BYTES) throw new IOException("File Word quá lớn");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Document parse(byte[] xml) throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);                               // dùng tên thẻ có tiền tố: w:p, w:t
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);   // chống XXE
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        return b.parse(new ByteArrayInputStream(xml));
    }

    private static String paragraphs(Document doc) {
        StringBuilder sb = new StringBuilder();
        NodeList ps = doc.getElementsByTagName("w:p");
        for (int i = 0; i < ps.getLength(); i++) {
            appendRuns(ps.item(i), sb);
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void appendRuns(Node node, StringBuilder sb) {
        for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            switch (c.getNodeName()) {
                case "w:t" -> sb.append(c.getTextContent());
                case "w:tab" -> sb.append(' ');
                case "w:br", "w:cr" -> sb.append('\n');
                case "w:p" -> { /* đoạn lồng nhau (hộp văn bản) đã được getElementsByTagName xử lý riêng */ }
                default -> appendRuns(c, sb);
            }
        }
    }
}
