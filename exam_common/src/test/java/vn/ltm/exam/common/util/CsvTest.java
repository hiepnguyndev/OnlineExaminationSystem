package vn.ltm.exam.common.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Bộ đọc/ghi CSV: ngoặc kép, dấu phẩy, xuống dòng trong ô, BOM, \r\n, số dòng báo lỗi. */
class CsvTest {

    @Test
    void parsesQuotedCellsAndLineNumbers() {
        String text = "﻿content,topic,A\r\n"
                + "\"Có dấu, phẩy\",Mạng,x\r\n"
                + "\"Nhiều\ndòng\",\"Có \"\"ngoặc\"\"\",y\n"
                + "cuối,,z";
        List<Csv.Row> rows = Csv.parse(text);
        assertEquals(4, rows.size());
        assertEquals("content", rows.get(0).get(0));                 // BOM đã bị bỏ
        assertEquals("Có dấu, phẩy", rows.get(1).get(0));
        assertEquals("Nhiều\ndòng", rows.get(2).get(0));
        assertEquals("Có \"ngoặc\"", rows.get(2).get(1));
        assertEquals(3, rows.get(2).line());
        assertEquals(5, rows.get(3).line());                        // dòng 3 chiếm 2 dòng vật lý
        assertEquals("", rows.get(3).get(1));
        assertEquals("", rows.get(3).get(9));                       // cột không tồn tại -> rỗng
    }

    @Test
    void escapeRoundTrip() {
        List<String> values = List.of("thường", "có,phẩy", "có \"ngoặc\"", "xuống\ndòng");
        String line = Csv.toLine(values);
        assertEquals(values, Csv.parse(line).get(0).cells());
    }
}
