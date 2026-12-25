package com.sticks3.companion;

import java.io.InputStream;

/**
 * Backward-compatible facade delegating all document parsing to OfficeConverter.
 */
public class DocxConverter {
    public static String readFileToMarkdown(InputStream in, String fileName) throws Exception {
        return OfficeConverter.readFileToMarkdown(in, fileName);
    }

    public static String normalizeLatex(String s) {
        return OfficeConverter.normalizeLatex(s);
    }
}
