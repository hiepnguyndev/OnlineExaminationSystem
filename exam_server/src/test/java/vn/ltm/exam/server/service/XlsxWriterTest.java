package vn.ltm.exam.server.service;

import org.junit.jupiter.api.Test;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XlsxWriterTest {
    @Test
    void everyPartIsValidXmlAndTextIsEscaped() throws Exception {
        byte[] file = XlsxWriter.write("Bảng điểm", List.of(List.of("Họ tên", "Điểm"),
                Arrays.asList("=HYPERLINK(\"x\") <Nguyễn & Trần>\u0001", 7.25), Arrays.asList("Vắng", null)), new int[]{20, 8});
        int parts = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; parts++) {
                var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(zip.readAllBytes()));
                if (!e.getName().endsWith("sheet1.xml")) continue;
                assertEquals("=HYPERLINK(\"x\") <Nguyễn & Trần>", doc.getElementsByTagName("t").item(2).getTextContent());
                assertEquals("7.25", doc.getElementsByTagName("v").item(0).getTextContent());
                assertEquals(0, doc.getElementsByTagName("f").getLength());
            }
        }
        assertEquals(6, parts);
        assertTrue(file.length < 5000);
    }
}
