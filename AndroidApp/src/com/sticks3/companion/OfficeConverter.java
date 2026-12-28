package com.sticks3.companion;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure-Java Microsoft Office, OpenDocument & text converter for StickS3:
 * - Modern OOXML: .docx (with OMML equations -> LaTeX), .xlsx, .pptx
 * - Legacy Binary OLE2: .doc, .xls, .ppt
 * - OpenDocument: .odt, .ods, .odp
 * - Plain / Structured: .csv, .tsv, .rtf, .html, .htm, .txt, .md
 * Zero external dependencies — outputs clean UTF-8 NFC Markdown ready for StickS3's 2D Math renderer.
 */
public class OfficeConverter {

    private static final int MAX_INPUT_BYTES = 24 * 1024 * 1024;
    private static final int MAX_ZIP_TOTAL_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES = 512;
    private static final int MAX_OLE_STREAM_BYTES = 16 * 1024 * 1024;

    public static String readFileToMarkdown(InputStream in, String fileName) throws Exception {
        if (in == null) return "";
        String lower = (fileName != null) ? fileName.toLowerCase(Locale.ROOT) : "";
        byte[] all = readAllBytes(in);
        if (all.length == 0) return "";

        // Magic-byte detection FIRST (fixes .docx/.rtf renamed as .doc dumping binary garbage!)
        if (isZip(all)) {
            Map<String, byte[]> zip = readZipEntries(all);
            if (zip.containsKey("word/document.xml")) return convertDocxFromZip(zip);
            if (zip.containsKey("xl/workbook.xml")) return convertXlsxFromZip(zip);
            if (zip.containsKey("ppt/presentation.xml")) return convertPptxFromZip(zip);
            if (zip.containsKey("content.xml")) {
                String odfExt = lower.endsWith(".ods") ? ".ods" : (lower.endsWith(".odp") ? ".odp" : ".odt");
                return convertOdfFromZip(zip, odfExt);
            }
        }
        if (isRtf(all)) {
            return convertRtf(all);
        }
        if (isOle2(all)) {
            Ole2Reader ole = new Ole2Reader(all);
            if (ole.hasStream("WordDocument")) return parseOleDoc(ole);
            if (ole.hasStream("Workbook") || ole.hasStream("Book")) return parseOleXls(ole);
            if (ole.hasStream("PowerPoint Document")) return parseOlePpt(ole);
        }

        if (lower.endsWith(".docx")) return convertDocx(all);
        if (lower.endsWith(".xlsx")) return convertXlsx(all);
        if (lower.endsWith(".pptx")) return convertPptx(all);
        if (lower.endsWith(".doc"))  return convertLegacyDoc(all);
        if (lower.endsWith(".xls"))  return convertLegacyXls(all);
        if (lower.endsWith(".ppt"))  return convertLegacyPpt(all);
        if (lower.endsWith(".odt") || lower.endsWith(".ods") || lower.endsWith(".odp")) return convertOdf(all, lower);
        if (lower.endsWith(".csv"))  return convertDelimited(decodeBestText(all), ',');
        if (lower.endsWith(".tsv"))  return convertDelimited(decodeBestText(all), '\t');
        if (lower.endsWith(".rtf"))  return convertRtf(all);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return convertHtml(decodeBestText(all));

        return normalizeLatex(decodeBestText(all));
    }

    public static String normalizeLatex(String s) {
        if (s == null) return "";
        // Strip NUL and non-printable ASCII control chars (keep \t, \n, \r) so StickS3 never chokes
        s = s.replaceAll("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]", "");
        s = Normalizer.normalize(s, Normalizer.Form.NFC);
        s = s.replace("\r\n", "\n").replace("\r", "\n");
        s = s.replace("\\[", "\n$$\n").replace("\\]", "\n$$\n");
        s = s.replace("\\(", "$").replace("\\)", "$");
        s = s.replaceAll("\n{3,}", "\n\n");
        return s.trim();
    }

    // =========================================================================
    // DOCX (Word OOXML + Tables + OMML Equations/Matrices/Limits/Accents)
    // =========================================================================
    private static String convertDocx(byte[] data) throws Exception {
        return convertDocxFromZip(readZipEntries(data));
    }

    private static String convertDocxFromZip(Map<String, byte[]> zip) throws Exception {
        byte[] xmlBytes = zip.get("word/document.xml");
        if (xmlBytes == null) throw new Exception("File .docx không có word/document.xml");
        XmlPullParser p = newParser(new String(xmlBytes, StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("p".equals(name)) {
                    String line = parseWordParagraph(p);
                    if (!line.isEmpty()) out.append(line).append("\n\n");
                } else if ("tbl".equals(name)) {
                    String tbl = parseWordTable(p);
                    if (!tbl.isEmpty()) out.append(tbl).append("\n");
                }
            }
            ev = p.next();
        }
        return normalizeLatex(out.toString());
    }

    private static String parseWordTable(XmlPullParser p) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        int ev = p.next();
        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tbl".equals(p.getName()))) {
            if (ev == XmlPullParser.START_TAG && "tr".equals(p.getName())) {
                List<String> cells = new ArrayList<>();
                ev = p.next();
                while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tr".equals(p.getName()))) {
                    if (ev == XmlPullParser.START_TAG && "tc".equals(p.getName())) {
                        StringBuilder cellBuf = new StringBuilder();
                        ev = p.next();
                        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tc".equals(p.getName()))) {
                            if (ev == XmlPullParser.START_TAG && "p".equals(p.getName())) {
                                String pl = parseWordParagraph(p).trim();
                                if (!pl.isEmpty()) {
                                    if (cellBuf.length() > 0) cellBuf.append("; ");
                                    cellBuf.append(pl);
                                }
                            }
                            ev = p.next();
                        }
                        cells.add(cellBuf.toString());
                    }
                    if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                }
                if (!cells.isEmpty()) rows.add(cells);
            }
            if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
        }
        return rowsToCards(rows);
    }

    private static String parseWordParagraph(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        String style = "";
        boolean isList = false;
        int ev = p.next();
        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "p".equals(p.getName()))) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if ("pStyle".equals(n)) {
                    style = attrVal(p, "val");
                } else if ("numPr".equals(n)) {
                    isList = true;
                } else if ("oMathPara".equals(n)) {
                    String m = parseOmlChildren(p, "oMathPara").trim();
                    if (!m.isEmpty()) sb.append("\n$$").append(m).append("$$\n");
                } else if ("oMath".equals(n)) {
                    String m = parseOmlChildren(p, "oMath").trim();
                    if (!m.isEmpty()) sb.append("$").append(m).append("$");
                } else if ("t".equals(n)) {
                    sb.append(readTagText(p));
                } else if ("br".equals(n)) {
                    sb.append("\n");
                } else if ("tab".equals(n)) {
                    sb.append(" ");
                }
            }
            if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) return "";
        String sl = style.toLowerCase(Locale.ROOT);
        if (sl.contains("heading1") || sl.equals("title")) return "# " + text;
        if (sl.contains("heading2") || sl.equals("subtitle")) return "## " + text;
        if (sl.contains("heading3")) return "### " + text;
        if (isList && !text.startsWith("- ")) return "- " + text;
        return text;
    }

    private static String parseOmlChildren(XmlPullParser p, String endTag) throws Exception {
        StringBuilder sb = new StringBuilder();
        int ev = p.next();
        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && endTag.equals(p.getName()))) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if ("oMath".equals(n)) {
                    sb.append(parseOmlChildren(p, "oMath"));
                } else if ("t".equals(n)) {
                    sb.append(mapMathText(readTagText(p)));
                } else if ("f".equals(n)) {
                    String num = "", den = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "f".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "num".equals(p.getName())) num = parseOmlChildren(p, "num");
                        else if (ev == XmlPullParser.START_TAG && "den".equals(p.getName())) den = parseOmlChildren(p, "den");
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("\\frac{").append(num).append("}{").append(den).append("}");
                } else if ("rad".equals(n)) {
                    String deg = "", e = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "rad".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "deg".equals(p.getName())) deg = parseOmlChildren(p, "deg").trim();
                        else if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) e = parseOmlChildren(p, "e");
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    if (!deg.isEmpty()) sb.append("\\sqrt[").append(deg).append("]{").append(e).append("}");
                    else sb.append("\\sqrt{").append(e).append("}");
                } else if ("sSup".equals(n)) {
                    String base = "", sup = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "sSup".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) base = parseOmlChildren(p, "e");
                        else if (ev == XmlPullParser.START_TAG && "sup".equals(p.getName())) sup = parseOmlChildren(p, "sup");
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("{").append(base).append("}^{").append(sup).append("}");
                } else if ("sSub".equals(n)) {
                    String base = "", sub = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "sSub".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) base = parseOmlChildren(p, "e");
                        else if (ev == XmlPullParser.START_TAG && "sub".equals(p.getName())) sub = parseOmlChildren(p, "sub");
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("{").append(base).append("}_{").append(sub).append("}");
                } else if ("sSubSup".equals(n)) {
                    String base = "", sub = "", sup = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "sSubSup".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) base = parseOmlChildren(p, "e");
                        else if (ev == XmlPullParser.START_TAG && "sub".equals(p.getName())) sub = parseOmlChildren(p, "sub");
                        else if (ev == XmlPullParser.START_TAG && "sup".equals(p.getName())) sup = parseOmlChildren(p, "sup");
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("{").append(base).append("}_{").append(sub).append("}^{").append(sup).append("}");
                } else if ("nary".equals(n)) {
                    String chr = "\\sum", sub = "", sup = "", e = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "nary".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG) {
                            String cn = p.getName();
                            if ("chr".equals(cn)) {
                                String v = attrVal(p, "val");
                                if ("∫".equals(v)) chr = "\\int";
                                else if ("∏".equals(v)) chr = "\\prod";
                                else chr = "\\sum";
                            } else if ("sub".equals(cn)) sub = parseOmlChildren(p, "sub").trim();
                            else if ("sup".equals(cn)) sup = parseOmlChildren(p, "sup").trim();
                            else if ("e".equals(cn)) e = parseOmlChildren(p, "e");
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append(chr);
                    if (!sub.isEmpty()) sb.append("_{").append(sub).append("}");
                    if (!sup.isEmpty()) sb.append("^{").append(sup).append("}");
                    sb.append(" ").append(e);
                } else if ("d".equals(n)) {
                    String beg = "(", end = ")", e = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "d".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG) {
                            String cn = p.getName();
                            if ("begChr".equals(cn)) { String v = attrVal(p, "val"); if (!v.isEmpty()) beg = v; }
                            else if ("endChr".equals(cn)) { String v = attrVal(p, "val"); if (!v.isEmpty()) end = v; }
                            else if ("e".equals(cn)) {
                                String part = parseOmlChildren(p, "e");
                                e = e.isEmpty() ? part : (e + ", " + part);
                            }
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("\\left").append(escapeDelim(beg)).append(e).append("\\right").append(escapeDelim(end));
                } else if ("m".equals(n)) {
                    List<List<String>> matRows = new ArrayList<>();
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "m".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "mr".equals(p.getName())) {
                            List<String> mr = new ArrayList<>();
                            ev = p.next();
                            while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "mr".equals(p.getName()))) {
                                if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) {
                                    mr.add(parseOmlChildren(p, "e").trim());
                                }
                                if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                            }
                            if (!mr.isEmpty()) matRows.add(mr);
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append("\\begin{pmatrix}");
                    for (int r = 0; r < matRows.size(); r++) {
                        if (r > 0) sb.append(" \\\\ ");
                        sb.append(String.join(" & ", matRows.get(r)));
                    }
                    sb.append("\\end{pmatrix}");
                } else if ("func".equals(n)) {
                    String fName = "", e = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "func".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "fName".equals(p.getName())) fName = parseOmlChildren(p, "fName").trim();
                        else if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) e = parseOmlChildren(p, "e").trim();
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    if (!fName.isEmpty() && !fName.startsWith("\\")) {
                        String fl = fName.toLowerCase(Locale.ROOT);
                        if (fl.equals("lim") || fl.equals("sin") || fl.equals("cos") || fl.equals("tan")
                            || fl.equals("log") || fl.equals("ln") || fl.equals("max") || fl.equals("min")) {
                            fName = "\\" + fl;
                        }
                    }
                    sb.append(fName).append(" ").append(e);
                } else if ("acc".equals(n)) {
                    String chr = "", e = "";
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "acc".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "chr".equals(p.getName())) chr = attrVal(p, "val");
                        else if (ev == XmlPullParser.START_TAG && "e".equals(p.getName())) e = parseOmlChildren(p, "e").trim();
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    String cmd = "\\vec";
                    if ("\u0302".equals(chr) || "^".equals(chr)) cmd = "\\hat";
                    else if ("\u0304".equals(chr) || "\u00AF".equals(chr) || "_".equals(chr)) cmd = "\\bar";
                    else if ("\u0303".equals(chr) || "~".equals(chr)) cmd = "\\tilde";
                    sb.append(cmd).append("{").append(e).append("}");
                }
            }
            if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
        }
        return sb.toString();
    }

    // =========================================================================
    // XLSX (Excel OOXML: workbook + rels + sharedStrings + sparse column index)
    // =========================================================================
    private static String convertXlsx(byte[] data) throws Exception {
        return convertXlsxFromZip(readZipEntries(data));
    }

    private static String convertXlsxFromZip(Map<String, byte[]> zip) throws Exception {
        byte[] wbBytes = zip.get("xl/workbook.xml");
        if (wbBytes == null) throw new Exception("File .xlsx không có xl/workbook.xml");

        List<String> sharedStrings = new ArrayList<>();
        byte[] ssBytes = zip.get("xl/sharedStrings.xml");
        if (ssBytes != null) {
            XmlPullParser ssp = newParser(new String(ssBytes, StandardCharsets.UTF_8));
            int ev = ssp.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "si".equals(ssp.getName())) {
                    StringBuilder sb = new StringBuilder();
                    ev = ssp.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "si".equals(ssp.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "t".equals(ssp.getName())) {
                            sb.append(readTagText(ssp));
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = ssp.next();
                    }
                    sharedStrings.add(sb.toString());
                }
                ev = ssp.next();
            }
        }

        Map<String, String> rels = parseRels(zip.get("xl/_rels/workbook.xml.rels"), "xl/");
        List<String[]> sheets = new ArrayList<>(); // [name, path]
        XmlPullParser wbp = newParser(new String(wbBytes, StandardCharsets.UTF_8));
        int ev = wbp.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "sheet".equals(wbp.getName())) {
                String name = attrVal(wbp, "name");
                String rid = attrVal(wbp, "id");
                String target = rels.get(rid);
                if (target != null) sheets.add(new String[]{name, target});
            }
            ev = wbp.next();
        }

        StringBuilder out = new StringBuilder();
        for (String[] sh : sheets) {
            byte[] sheetXml = zip.get(sh[1]);
            if (sheetXml == null) continue;
            List<List<String>> rows = parseXlsxSheet(new String(sheetXml, StandardCharsets.UTF_8), sharedStrings);
            if (rows.isEmpty()) continue;
            out.append("# Sheet: ").append(sh[0]).append("\n\n");
            out.append(rowsToCards(rows)).append("\n");
        }
        return normalizeLatex(out.toString());
    }

    private static List<List<String>> parseXlsxSheet(String xml, List<String> sst) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        XmlPullParser p = newParser(xml);
        int maxCols = 0;
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "row".equals(p.getName())) {
                Map<Integer, String> rowMap = new TreeMap<>();
                int nextCol = 0;
                ev = p.next();
                while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "row".equals(p.getName()))) {
                    if (ev == XmlPullParser.START_TAG && "c".equals(p.getName())) {
                        String ref = attrVal(p, "r");
                        String type = attrVal(p, "t");
                        int colIdx = ref.isEmpty() ? nextCol : colRefToIndex(ref);
                        nextCol = colIdx + 1;
                        String val = "";
                        ev = p.next();
                        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "c".equals(p.getName()))) {
                            if (ev == XmlPullParser.START_TAG) {
                                String cn = p.getName();
                                if ("v".equals(cn)) {
                                    String raw = readTagText(p);
                                    if ("s".equals(type)) {
                                        try {
                                            int sIdx = Integer.parseInt(raw.trim());
                                            val = (sIdx >= 0 && sIdx < sst.size()) ? sst.get(sIdx) : raw;
                                        } catch (Exception e) { val = raw; }
                                    } else if ("b".equals(type)) {
                                        val = "1".equals(raw.trim()) ? "TRUE" : "FALSE";
                                    } else {
                                        val = formatCleanNumber(raw);
                                    }
                                } else if ("t".equals(cn)) {
                                    val += readTagText(p);
                                }
                            }
                            if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                        }
                        if (!val.trim().isEmpty()) {
                            rowMap.put(colIdx, val.trim());
                            if (colIdx + 1 > maxCols) maxCols = colIdx + 1;
                        }
                    }
                    if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                }
                if (!rowMap.isEmpty()) {
                    List<String> dense = new ArrayList<>(Collections.nCopies(Math.max(1, maxCols), ""));
                    for (Map.Entry<Integer, String> en : rowMap.entrySet()) {
                        while (dense.size() <= en.getKey()) dense.add("");
                        dense.set(en.getKey(), en.getValue());
                    }
                    rows.add(dense);
                }
            }
            ev = p.next();
        }
        return rows;
    }

    private static int colRefToIndex(String ref) {
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c >= 'A' && c <= 'Z') col = col * 26 + (c - 'A' + 1);
            else if (c >= 'a' && c <= 'z') col = col * 26 + (c - 'a' + 1);
            else break;
        }
        return Math.max(0, col - 1);
    }

    private static String formatCleanNumber(String raw) {
        raw = raw.trim();
        try {
            if (raw.contains(".") || raw.contains("E") || raw.contains("e")) {
                double d = Double.parseDouble(raw);
                if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                    return String.valueOf((long) d);
                }
            }
        } catch (Exception ignored) {}
        return raw;
    }

    // =========================================================================
    // PPTX (PowerPoint OOXML: slide order + headings + bullets + tables + notes)
    // =========================================================================
    private static String convertPptx(byte[] data) throws Exception {
        return convertPptxFromZip(readZipEntries(data));
    }

    private static String convertPptxFromZip(Map<String, byte[]> zip) throws Exception {
        List<String> slidePaths = new ArrayList<>();
        byte[] presBytes = zip.get("ppt/presentation.xml");
        Map<String, String> rels = parseRels(zip.get("ppt/_rels/presentation.xml.rels"), "ppt/");
        if (presBytes != null) {
            XmlPullParser p = newParser(new String(presBytes, StandardCharsets.UTF_8));
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "sldId".equals(p.getName())) {
                    String rid = attrVal(p, "id");
                    String target = rels.get(rid);
                    if (target != null && zip.containsKey(target)) slidePaths.add(target);
                }
                ev = p.next();
            }
        }
        if (slidePaths.isEmpty()) {
            Pattern sp = Pattern.compile("^ppt/slides/slide(\\d+)\\.xml$");
            List<Map.Entry<Integer, String>> found = new ArrayList<>();
            for (String k : zip.keySet()) {
                Matcher m = sp.matcher(k);
                if (m.matches()) found.add(new AbstractMap.SimpleEntry<>(Integer.parseInt(m.group(1)), k));
            }
            found.sort(Comparator.comparingInt(Map.Entry::getKey));
            for (Map.Entry<Integer, String> en : found) slidePaths.add(en.getValue());
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < slidePaths.size(); i++) {
            String path = slidePaths.get(i);
            byte[] sXml = zip.get(path);
            if (sXml == null) continue;
            out.append("# Slide ").append(i + 1).append("\n\n");
            out.append(parsePptxXml(new String(sXml, StandardCharsets.UTF_8)));

            // Check matching notesSlideN.xml
            Matcher nm = Pattern.compile("slide(\\d+)\\.xml$").matcher(path);
            if (nm.find()) {
                byte[] nXml = zip.get("ppt/notesSlides/notesSlide" + nm.group(1) + ".xml");
                if (nXml != null) {
                    String note = parsePptxXml(new String(nXml, StandardCharsets.UTF_8)).trim();
                    if (!note.isEmpty()) {
                        out.append("\n**Ghi chú:** ").append(note).append("\n\n");
                    }
                }
            }
        }
        return normalizeLatex(out.toString());
    }

    private static String parsePptxXml(String xml) throws Exception {
        XmlPullParser p = newParser(xml);
        StringBuilder sb = new StringBuilder();
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if ("tbl".equals(n)) {
                    List<List<String>> rows = new ArrayList<>();
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tbl".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "tr".equals(p.getName())) {
                            List<String> cells = new ArrayList<>();
                            ev = p.next();
                            while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tr".equals(p.getName()))) {
                                if (ev == XmlPullParser.START_TAG && "tc".equals(p.getName())) {
                                    StringBuilder cb = new StringBuilder();
                                    ev = p.next();
                                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "tc".equals(p.getName()))) {
                                        if (ev == XmlPullParser.START_TAG && "t".equals(p.getName())) {
                                            cb.append(readTagText(p));
                                        }
                                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                                    }
                                    cells.add(cb.toString().trim());
                                }
                                if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                            }
                            if (!cells.isEmpty()) rows.add(cells);
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    sb.append(rowsToCards(rows)).append("\n");
                } else if ("oMathPara".equals(n)) {
                    String m = parseOmlChildren(p, "oMathPara").trim();
                    if (!m.isEmpty()) sb.append("\n$$").append(m).append("$$\n\n");
                } else if ("oMath".equals(n)) {
                    String m = parseOmlChildren(p, "oMath").trim();
                    if (!m.isEmpty()) sb.append("$").append(m).append("$");
                } else if ("p".equals(n)) {
                    StringBuilder line = new StringBuilder();
                    boolean isBullet = false;
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "p".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG) {
                            String pn = p.getName();
                            if ("buChar".equals(pn) || "buAutoNum".equals(pn)) isBullet = true;
                            else if ("oMath".equals(pn)) line.append("$").append(parseOmlChildren(p, "oMath").trim()).append("$");
                            else if ("t".equals(pn)) line.append(readTagText(p));
                            else if ("br".equals(pn)) line.append("\n");
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    String t = line.toString().trim();
                    if (!t.isEmpty()) {
                        if (isBullet && !t.startsWith("- ")) sb.append("- ").append(t).append("\n");
                        else sb.append(t).append("\n\n");
                    }
                }
            }
            ev = p.next();
        }
        return sb.toString();
    }

    // =========================================================================
    // OpenDocument (.odt, .ods, .odp)
    // =========================================================================
    private static String convertOdf(byte[] data, String ext) throws Exception {
        return convertOdfFromZip(readZipEntries(data), ext);
    }

    private static String convertOdfFromZip(Map<String, byte[]> zip, String ext) throws Exception {
        byte[] content = zip.get("content.xml");
        if (content == null) throw new Exception("File OpenDocument không có content.xml");
        XmlPullParser p = newParser(new String(content, StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if ("table".equals(n)) {
                    String tName = attrVal(p, "name");
                    if (!tName.isEmpty() && ext.endsWith(".ods")) out.append("# Sheet: ").append(tName).append("\n\n");
                    List<List<String>> rows = new ArrayList<>();
                    ev = p.next();
                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "table".equals(p.getName()))) {
                        if (ev == XmlPullParser.START_TAG && "table-row".equals(p.getName())) {
                            List<String> cells = new ArrayList<>();
                            ev = p.next();
                            while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "table-row".equals(p.getName()))) {
                                if (ev == XmlPullParser.START_TAG && "table-cell".equals(p.getName())) {
                                    int rep = 1;
                                    try {
                                        String rs = attrVal(p, "number-columns-repeated");
                                        if (!rs.isEmpty()) rep = Math.min(32, Integer.parseInt(rs));
                                    } catch (Exception ignored) {}
                                    StringBuilder cb = new StringBuilder();
                                    ev = p.next();
                                    while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && "table-cell".equals(p.getName()))) {
                                        if (ev == XmlPullParser.START_TAG && "p".equals(p.getName())) {
                                            if (cb.length() > 0) cb.append("; ");
                                            cb.append(readNestedText(p, "p"));
                                        }
                                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                                    }
                                    String cv = cb.toString().trim();
                                    for (int k = 0; k < rep; k++) {
                                        if (cv.isEmpty() && rep > 4) break;
                                        cells.add(cv);
                                    }
                                }
                                if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                            }
                            boolean any = false;
                            for (String c : cells) if (!c.isEmpty()) { any = true; break; }
                            if (any) rows.add(cells);
                        }
                        if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
                    }
                    out.append(rowsToCards(rows)).append("\n");
                } else if ("h".equals(n)) {
                    String t = readNestedText(p, "h").trim();
                    if (!t.isEmpty()) out.append("## ").append(t).append("\n\n");
                } else if ("p".equals(n)) {
                    String t = readNestedText(p, "p").trim();
                    if (!t.isEmpty()) out.append(t).append("\n\n");
                }
            }
            ev = p.next();
        }
        return normalizeLatex(out.toString());
    }

    // =========================================================================
    // CSV / TSV (RFC-4180 aware -> clean card blocks)
    // =========================================================================
    private static String convertDelimited(String text, char sep) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuote) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else {
                    field.append(c);
                }
            } else {
                if (c == '"') inQuote = true;
                else if (c == sep) { row.add(field.toString().trim()); field.setLength(0); }
                else if (c == '\r' || c == '\n') {
                    if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    row.add(field.toString().trim()); field.setLength(0);
                    if (row.size() > 1 || !row.get(0).isEmpty()) rows.add(row);
                    row = new ArrayList<>();
                } else {
                    field.append(c);
                }
            }
        }
        row.add(field.toString().trim());
        if (row.size() > 1 || !row.get(0).isEmpty()) rows.add(row);
        return normalizeLatex(rowsToCards(rows));
    }

    // =========================================================================
    // RTF (Strips control groups, decodes Unicode escapes & hex escapes)
    // =========================================================================
    private static String convertRtf(byte[] data) {
        String s = new String(data, Charset.forName("windows-1252"));
        StringBuilder out = new StringBuilder();
        int i = 0, len = s.length();
        int depth = 0;
        int skipDepth = -1;
        while (i < len) {
            char c = s.charAt(i++);
            if (c == '{') {
                depth++;
                if (skipDepth < 0 && i < len && s.charAt(i) == '\\') {
                    int j = i + 1;
                    while (j < len && Character.isLetter(s.charAt(j))) j++;
                    String kw = s.substring(i + 1, j);
                    if ("fonttbl".equals(kw) || "colortbl".equals(kw) || "stylesheet".equals(kw)
                        || "pict".equals(kw) || "info".equals(kw) || "header".equals(kw) || "footer".equals(kw)) {
                        skipDepth = depth;
                    } else if (i + 1 < len && s.charAt(i + 1) == '*') {
                        skipDepth = depth;
                    }
                }
            } else if (c == '}') {
                if (skipDepth == depth) skipDepth = -1;
                depth = Math.max(0, depth - 1);
            } else if (skipDepth >= 0) {
                continue;
            } else if (c == '\\') {
                if (i >= len) break;
                char next = s.charAt(i++);
                if (next == '\\' || next == '{' || next == '}') {
                    out.append(next);
                } else if (next == '\'') {
                    if (i + 1 < len) {
                        try {
                            int b = Integer.parseInt(s.substring(i, i + 2), 16);
                            out.append((char) b);
                            i += 2;
                        } catch (Exception ignored) {}
                    }
                } else if (next == '~') {
                    out.append(' ');
                } else if (Character.isLetter(next)) {
                    int start = i - 1;
                    while (i < len && Character.isLetter(s.charAt(i))) i++;
                    String word = s.substring(start, i);
                    int numStart = i;
                    if (i < len && s.charAt(i) == '-') i++;
                    while (i < len && Character.isDigit(s.charAt(i))) i++;
                    String numStr = s.substring(numStart, i);
                    if (i < len && s.charAt(i) == ' ') i++;

                    if ("par".equals(word) || "line".equals(word)) out.append('\n');
                    else if ("tab".equals(word)) out.append(' ');
                    else if ("u".equals(word) && !numStr.isEmpty()) {
                        try {
                            int code = Integer.parseInt(numStr);
                            if (code < 0) code += 65536;
                            out.append((char) code);
                            if (i < len && s.charAt(i) != '\\' && s.charAt(i) != '{' && s.charAt(i) != '}') i++;
                        } catch (Exception ignored) {}
                    }
                }
            } else if (c != '\r' && c != '\n') {
                out.append(c);
            }
        }
        return normalizeLatex(out.toString());
    }

    // =========================================================================
    // HTML / HTM
    // =========================================================================
    private static String convertHtml(String html) {
        String s = html;
        s = s.replaceAll("(?is)<(script|style|head)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<h1[^>]*>", "\n# ").replaceAll("(?i)</h1>", "\n\n");
        s = s.replaceAll("(?i)<h2[^>]*>", "\n## ").replaceAll("(?i)</h2>", "\n\n");
        s = s.replaceAll("(?i)<h3[^>]*>", "\n### ").replaceAll("(?i)</h3>", "\n\n");
        s = s.replaceAll("(?i)<li[^>]*>", "\n- ").replaceAll("(?i)</li>", "");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|tr)>", "\n\n");
        s = s.replaceAll("(?i)</(td|th)>", " | ");
        s = s.replaceAll("(?s)<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
             .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'");
        return normalizeLatex(s);
    }

    // =========================================================================
    // Legacy Binary Office (.doc, .xls, .ppt) via built-in OLE2 CFBF Reader
    // =========================================================================
    private static String convertLegacyDoc(byte[] data) throws Exception {
        if (!isOle2(data)) return convertHtmlOrTextFallback(data);
        return parseOleDoc(new Ole2Reader(data));
    }

    private static String parseOleDoc(Ole2Reader ole) throws Exception {
        byte[] wd = ole.getStream("WordDocument");
        if (wd == null || wd.length < 0x1B0) throw new Exception("File .doc không hợp lệ (thiếu WordDocument)");
        int flags = u16(wd, 0x0A);
        if ((flags & 0x0100) != 0) throw new Exception("File .doc đang đặt mật khẩu bảo vệ!");
        boolean use1Table = (flags & 0x0200) != 0;
        byte[] tbl = ole.getStream(use1Table ? "1Table" : "0Table");
        if (tbl == null) tbl = ole.getStream(use1Table ? "0Table" : "1Table");

        // Try exact Piece Table (fcClx / lcbClx at FIB offset 0x01A2)
        if (tbl != null && wd.length >= 0x01AA) {
            int fcClx = i32(wd, 0x01A2);
            int lcbClx = i32(wd, 0x01A6);
            if (fcClx >= 0 && lcbClx > 5 && fcClx + lcbClx <= tbl.length) {
                int pos = fcClx;
                int end = fcClx + lcbClx;
                while (pos < end && tbl[pos] == 0x01) {
                    if (pos + 3 > end) break;
                    int grpLen = u16(tbl, pos + 1);
                    pos += 3 + grpLen;
                }
                if (pos + 5 <= end && tbl[pos] == 0x02) {
                    int pcdtLen = i32(tbl, pos + 1);
                    int pcdtStart = pos + 5;
                    if (pcdtLen >= 16 && pcdtStart + pcdtLen <= end) {
                        int nPieces = (pcdtLen - 4) / 12;
                        StringBuilder out = new StringBuilder();
                        int pcdBase = pcdtStart + (nPieces + 1) * 4;
                        for (int i = 0; i < nPieces; i++) {
                            int cp0 = i32(tbl, pcdtStart + i * 4);
                            int cp1 = i32(tbl, pcdtStart + (i + 1) * 4);
                            int charCount = cp1 - cp0;
                            if (charCount <= 0) continue;
                            int fcRaw = i32(tbl, pcdBase + i * 8 + 2);
                            boolean compressed = (fcRaw & 0x40000000) != 0;
                            int fc = fcRaw & 0x3FFFFFFF;
                            if (compressed) {
                                int off = fc / 2;
                                if (off >= 0 && off + charCount <= wd.length) {
                                    out.append(new String(wd, off, charCount, Charset.forName("windows-1252")));
                                }
                            } else {
                                int byteLen = charCount * 2;
                                if (fc >= 0 && fc + byteLen <= wd.length) {
                                    out.append(new String(wd, fc, byteLen, StandardCharsets.UTF_16LE));
                                }
                            }
                        }
                        String cleaned = cleanDocText(out.toString());
                        if (!cleaned.isEmpty()) return normalizeLatex(cleaned);
                    }
                }
            }
        }
        return normalizeLatex(cleanDocText(extractReadableRuns(wd)));
    }

    private static String cleanDocText(String raw) {
        StringBuilder sb = new StringBuilder();
        int fieldDepth = 0;
        boolean inFieldCode = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == 0x13) { // Word field begin (instruction part starts)
                fieldDepth++;
                inFieldCode = true;
                continue;
            } else if (c == 0x14) { // Word field separator (visible display text starts)
                inFieldCode = false;
                continue;
            } else if (c == 0x15) { // Word field end
                if (fieldDepth > 0) fieldDepth--;
                if (fieldDepth == 0) inFieldCode = false;
                continue;
            } else if (c == 0x01 || c == 0x08 || c == 0x00) {
                continue;
            }
            if (inFieldCode) continue;
            if (c == '\r' || c == 0x0B) sb.append('\n');
            else if (c == 0x07) sb.append(" | ");
            else if (c == '\t') sb.append(' ');
            else if (c >= 0x20 || c == '\n') sb.append(c);
        }
        return sb.toString();
    }

    private static String convertLegacyXls(byte[] data) throws Exception {
        if (!isOle2(data)) return convertHtmlOrTextFallback(data);
        return parseOleXls(new Ole2Reader(data));
    }

    private static String parseOleXls(Ole2Reader ole) throws Exception {
        byte[] wb = ole.getStream("Workbook");
        if (wb == null) wb = ole.getStream("Book");
        if (wb == null) throw new Exception("File .xls không có luồng Workbook");

        List<String> sheetNames = new ArrayList<>();
        List<Integer> sheetOffsets = new ArrayList<>();
        List<String> sst = new ArrayList<>();

        // Pass 1: collect BOUNDSHEET names & SST shared strings
        int pos = 0;
        while (pos + 4 <= wb.length) {
            int recType = u16(wb, pos);
            int recLen = u16(wb, pos + 2);
            int body = pos + 4;
            if (body + recLen > wb.length) break;

            if (recType == 0x0085 && recLen >= 8) { // BOUNDSHEET
                int bofOff = i32(wb, body);
                int nameLen = wb[body + 6] & 0xFF;
                boolean uni = (wb[body + 7] & 0x01) != 0;
                int bytesNeeded = uni ? nameLen * 2 : nameLen;
                String sName = "Sheet";
                if (body + 8 + bytesNeeded <= wb.length) {
                    sName = uni
                        ? new String(wb, body + 8, bytesNeeded, StandardCharsets.UTF_16LE)
                        : new String(wb, body + 8, bytesNeeded, Charset.forName("windows-1252"));
                }
                sheetOffsets.add(bofOff);
                sheetNames.add(sName);
            } else if (recType == 0x00FC && recLen >= 8) { // SST (+ possible CONTINUE 0x003C)
                List<byte[]> chunks = new ArrayList<>();
                byte[] first = Arrays.copyOfRange(wb, body, body + recLen);
                chunks.add(first);
                int scan = body + recLen;
                while (scan + 4 <= wb.length && u16(wb, scan) == 0x003C) {
                    int clen = u16(wb, scan + 2);
                    if (scan + 4 + clen > wb.length) break;
                    chunks.add(Arrays.copyOfRange(wb, scan + 4, scan + 4 + clen));
                    scan += 4 + clen;
                }
                parseBiff8Sst(chunks, sst);
                pos = scan;
                continue;
            }
            pos = body + recLen;
        }

        // Pass 2: parse cell values per sheet
        StringBuilder out = new StringBuilder();
        for (int si = 0; si < sheetOffsets.size(); si++) {
            int start = sheetOffsets.get(si);
            int end = (si + 1 < sheetOffsets.size()) ? sheetOffsets.get(si + 1) : wb.length;
            if (start < 0 || start >= wb.length) continue;
            Map<Integer, Map<Integer, String>> grid = new TreeMap<>();
            int maxCol = 0;
            int p = start;
            while (p + 4 <= end && p + 4 <= wb.length) {
                int rt = u16(wb, p);
                int rl = u16(wb, p + 2);
                int b = p + 4;
                if (b + rl > wb.length) break;
                if (rt == 0x000A) break; // EOF of sheet
                if (rt == 0x00FD && rl >= 10) { // LABELSST
                    int r = u16(wb, b), c = u16(wb, b + 2), idx = i32(wb, b + 6);
                    String val = (idx >= 0 && idx < sst.size()) ? sst.get(idx) : "";
                    maxCol = putGrid(grid, r, c, val, maxCol);
                } else if (rt == 0x0204 && rl >= 8) { // LABEL
                    int r = u16(wb, b), c = u16(wb, b + 2), sl = u16(wb, b + 6);
                    if (b + 8 + sl <= wb.length) {
                        boolean uni = rl > 8 + sl && (wb[b + 8] & 0x01) != 0;
                        String val = uni && b + 9 + sl * 2 <= wb.length
                            ? new String(wb, b + 9, sl * 2, StandardCharsets.UTF_16LE)
                            : new String(wb, b + 8, sl, Charset.forName("windows-1252"));
                        maxCol = putGrid(grid, r, c, val, maxCol);
                    }
                } else if (rt == 0x0203 && rl >= 14) { // NUMBER
                    int r = u16(wb, b), c = u16(wb, b + 2);
                    double d = Double.longBitsToDouble(i64(wb, b + 6));
                    maxCol = putGrid(grid, r, c, formatCleanNumber(String.valueOf(d)), maxCol);
                } else if (rt == 0x027E && rl >= 10) { // RK
                    int r = u16(wb, b), c = u16(wb, b + 2);
                    maxCol = putGrid(grid, r, c, formatCleanNumber(String.valueOf(decodeRk(i32(wb, b + 6)))), maxCol);
                } else if (rt == 0x00BD && rl >= 6) { // MULRK
                    int r = u16(wb, b), cFirst = u16(wb, b + 2);
                    int cLast = u16(wb, b + rl - 2);
                    int count = cLast - cFirst + 1;
                    for (int k = 0; k < count && b + 4 + k * 6 + 6 <= b + rl - 2; k++) {
                        int rk = i32(wb, b + 4 + k * 6 + 2);
                        maxCol = putGrid(grid, r, cFirst + k, formatCleanNumber(String.valueOf(decodeRk(rk))), maxCol);
                    }
                } else if (rt == 0x0205 && rl >= 8) { // BOOLERR
                    int r = u16(wb, b), c = u16(wb, b + 2);
                    if (wb[b + 7] == 0) {
                        maxCol = putGrid(grid, r, c, wb[b + 6] != 0 ? "TRUE" : "FALSE", maxCol);
                    }
                }
                p = b + rl;
            }
            if (!grid.isEmpty()) {
                List<List<String>> rows = new ArrayList<>();
                for (Map<Integer, String> rm : grid.values()) {
                    List<String> dense = new ArrayList<>(Collections.nCopies(maxCol + 1, ""));
                    for (Map.Entry<Integer, String> en : rm.entrySet()) dense.set(en.getKey(), en.getValue());
                    rows.add(dense);
                }
                out.append("# Sheet: ").append(sheetNames.get(si)).append("\n\n");
                out.append(rowsToCards(rows)).append("\n");
            }
        }
        return normalizeLatex(out.toString());
    }

    private static int putGrid(Map<Integer, Map<Integer, String>> grid, int r, int c, String val, int maxCol) {
        if (val == null || val.trim().isEmpty()) return maxCol;
        grid.computeIfAbsent(r, k -> new TreeMap<>()).put(c, val.trim());
        return Math.max(maxCol, c);
    }

    private static double decodeRk(int rk) {
        boolean div100 = (rk & 0x01) != 0;
        boolean isInt = (rk & 0x02) != 0;
        double val;
        if (isInt) {
            val = rk >> 2;
        } else {
            long bits = ((long) (rk & 0xFFFFFFFC)) << 32;
            val = Double.longBitsToDouble(bits);
        }
        return div100 ? (val / 100.0) : val;
    }

    private static void parseBiff8Sst(List<byte[]> chunks, List<String> out) {
        if (chunks.isEmpty() || chunks.get(0).length < 8) return;
        int totalUnique = i32(chunks.get(0), 4);
        if (totalUnique <= 0) return;
        if (totalUnique > 200000) totalUnique = 200000;
        int ci = 0, off = 8;
        for (int s = 0; s < totalUnique && ci < chunks.size(); s++) {
            if (off + 3 > chunks.get(ci).length) { ci++; off = 0; if (ci >= chunks.size() || chunks.get(ci).length < 3) break; }
            byte[] cur = chunks.get(ci);
            int cch = u16(cur, off); off += 2;
            int grbit = cur[off++] & 0xFF;
            boolean uni = (grbit & 0x01) != 0;
            boolean hasExt = (grbit & 0x04) != 0;
            boolean hasRich = (grbit & 0x08) != 0;
            int rtRuns = 0, extLen = 0;
            if (hasRich) {
                if (off + 2 > cur.length) break;
                rtRuns = u16(cur, off); off += 2;
                if (rtRuns < 0) rtRuns = 0;
            }
            if (hasExt) {
                if (off + 4 > cur.length) break;
                extLen = i32(cur, off); off += 4;
                if (extLen < 0) break;
            }
            StringBuilder sb = new StringBuilder();
            int rem = cch;
            while (rem > 0 && ci < chunks.size()) {
                cur = chunks.get(ci);
                if (off >= cur.length) {
                    ci++; off = 0;
                    if (ci >= chunks.size()) break;
                    cur = chunks.get(ci);
                    if (off < cur.length) uni = (cur[off++] & 0x01) != 0;
                    continue;
                }
                int avail = cur.length - off;
                int take = uni ? Math.min(rem, avail / 2) : Math.min(rem, avail);
                if (take == 0) { ci++; off = 0; if (ci < chunks.size() && chunks.get(ci).length > 0) uni = (chunks.get(ci)[off++] & 0x01) != 0; continue; }
                if (uni) {
                    sb.append(new String(cur, off, take * 2, StandardCharsets.UTF_16LE));
                    off += take * 2;
                } else {
                    sb.append(new String(cur, off, take, Charset.forName("windows-1252")));
                    off += take;
                }
                rem -= take;
            }
            int skip = rtRuns * 4 + extLen;
            while (skip > 0 && ci < chunks.size()) {
                int avail = chunks.get(ci).length - off;
                int step = Math.min(skip, avail);
                off += step;
                skip -= step;
                if (skip > 0) { ci++; off = 0; }
            }
            out.add(sb.toString());
        }
    }

    private static String convertLegacyPpt(byte[] data) throws Exception {
        if (!isOle2(data)) return convertHtmlOrTextFallback(data);
        return parseOlePpt(new Ole2Reader(data));
    }

    private static String parseOlePpt(Ole2Reader ole) throws Exception {
        byte[] ppt = ole.getStream("PowerPoint Document");
        if (ppt == null) throw new Exception("File .ppt không có PowerPoint Document");
        StringBuilder out = new StringBuilder();
        int slideIdx = 0;
        int pos = 0;
        while (pos + 8 <= ppt.length) {
            int verInst = u16(ppt, pos);
            int recType = u16(ppt, pos + 2);
            long recLen = u32(ppt, pos + 4);
            int ver = verInst & 0x0F;
            if (recLen < 0 || recLen > (long) (ppt.length - pos - 8) || recLen > MAX_OLE_STREAM_BYTES) break;
            if (recType == 0x03EE) { // Slide container
                slideIdx++;
                out.append("\n# Slide ").append(slideIdx).append("\n\n");
            }
            if (ver == 0x0F) {
                pos += 8; // Recurse into container records
                continue;
            }
            if (recType == 0x0FA0 && recLen > 0) { // TextCharsAtom (UTF-16LE)
                String t = cleanDocText(new String(ppt, pos + 8, (int) recLen, StandardCharsets.UTF_16LE)).trim();
                if (!t.isEmpty()) out.append(t).append("\n\n");
            } else if (recType == 0x0FA8 && recLen > 0) { // TextBytesAtom (CP1252)
                String t = cleanDocText(new String(ppt, pos + 8, (int) recLen, Charset.forName("windows-1252"))).trim();
                if (!t.isEmpty()) out.append(t).append("\n\n");
            }
            pos += 8 + (int) recLen;
        }
        return normalizeLatex(out.toString());
    }

    private static String convertHtmlOrTextFallback(byte[] data) {
        String txt = decodeBestText(data);
        if (txt.toLowerCase(Locale.ROOT).contains("<html") || txt.toLowerCase(Locale.ROOT).contains("<body")) {
            return convertHtml(txt);
        }
        return normalizeLatex(txt);
    }

    private static String extractReadableRuns(byte[] buf) {
        StringBuilder sb = new StringBuilder();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i + 1 < buf.length; i += 2) {
            char c = (char) u16(buf, i);
            boolean ok = (c >= 0x20 && c <= 0x7E) || (c >= 0x00C0 && c <= 0x024F) || (c >= 0x1EA0 && c <= 0x1EF9) || c == '\r' || c == '\n';
            if (ok) run.append(c);
            else {
                if (run.length() >= 8) sb.append(run).append('\n');
                run.setLength(0);
            }
        }
        if (run.length() >= 8) sb.append(run);
        return sb.toString();
    }

    // Minimal Pure-Java OLE2 Compound File Binary Format (CFBF) Reader
    private static class Ole2Reader {
        private final byte[] data;
        private final int sectorSize;
        private final int miniSectorSize;
        private final int miniCutoff;
        private final int[] fat;
        private final int[] miniFat;
        private final Map<String, int[]> streams = new HashMap<>(); // [startSector, size]
        private byte[] miniStream = new byte[0];

        Ole2Reader(byte[] data) throws Exception {
            this.data = data;
            if (data.length < 512) throw new Exception("File OLE2 quá ngắn");
            int secShift = u16(data, 30);
            int miniShift = u16(data, 32);
            if (secShift < 7 || secShift > 16) throw new Exception("Header OLE2 không hợp lệ (secShift)");
            if (miniShift < 4 || miniShift > secShift) miniShift = 6;
            this.sectorSize = 1 << secShift;
            this.miniSectorSize = 1 << miniShift;
            this.miniCutoff = i32(data, 56);
            int nFatSectors = Math.max(0, Math.min(i32(data, 44), 8192));
            int dirStart = i32(data, 48);
            int miniFatStart = i32(data, 60);
            int nMiniFatSectors = Math.max(0, Math.min(i32(data, 64), 4096));
            int difatStart = i32(data, 68);
            int nDifatSectors = Math.max(0, Math.min(i32(data, 72), 1024));

            List<Integer> fatSectors = new ArrayList<>();
            for (int i = 0; i < 109 && fatSectors.size() < nFatSectors; i++) {
                int s = i32(data, 76 + i * 4);
                if (s >= 0) fatSectors.add(s);
            }
            int nextDifat = difatStart;
            for (int d = 0; d < nDifatSectors && nextDifat >= 0 && fatSectors.size() < nFatSectors; d++) {
                int off = sectorOffset(nextDifat);
                if (off < 0 || off + sectorSize > data.length) break;
                int entries = sectorSize / 4 - 1;
                for (int i = 0; i < entries && fatSectors.size() < nFatSectors; i++) {
                    int s = i32(data, off + i * 4);
                    if (s >= 0) fatSectors.add(s);
                }
                nextDifat = i32(data, off + entries * 4);
            }

            List<Integer> fatList = new ArrayList<>();
            for (int fs : fatSectors) {
                int off = sectorOffset(fs);
                if (off < 0 || off + sectorSize > data.length) continue;
                for (int i = 0; i < sectorSize; i += 4) fatList.add(i32(data, off + i));
            }
            this.fat = new int[fatList.size()];
            for (int i = 0; i < fatList.size(); i++) fat[i] = fatList.get(i);

            if (miniFatStart >= 0 && nMiniFatSectors > 0) {
                byte[] mfBytes = readChain(miniFatStart, nMiniFatSectors * sectorSize);
                this.miniFat = new int[mfBytes.length / 4];
                for (int i = 0; i < miniFat.length; i++) miniFat[i] = i32(mfBytes, i * 4);
            } else {
                this.miniFat = new int[0];
            }

            byte[] dirBytes = readChain(dirStart, -1);
            int rootMiniStart = -2, rootMiniSize = 0;
            for (int off = 0; off + 128 <= dirBytes.length; off += 128) {
                int nameBytes = u16(dirBytes, off + 64);
                int type = dirBytes[off + 66] & 0xFF;
                if (type == 0 || nameBytes < 2 || nameBytes > 64) continue;
                String name = new String(dirBytes, off, nameBytes - 2, StandardCharsets.UTF_16LE);
                int startSec = i32(dirBytes, off + 116);
                int size = i32(dirBytes, off + 120);
                if (type == 5) { // Root entry holds MiniStream
                    rootMiniStart = startSec;
                    rootMiniSize = size;
                } else if (type == 2) {
                    streams.put(name, new int[]{startSec, size});
                }
            }
            if (rootMiniStart >= 0 && rootMiniSize > 0) {
                this.miniStream = readChain(rootMiniStart, rootMiniSize);
            }
        }

        boolean hasStream(String name) { return streams.containsKey(name); }

        byte[] getStream(String name) {
            int[] meta = streams.get(name);
            if (meta == null || meta[1] <= 0) return null;
            if (meta[1] < miniCutoff && miniFat.length > 0 && miniStream.length > 0) {
                return readMiniChain(meta[0], meta[1]);
            }
            return readChain(meta[0], meta[1]);
        }

        private int sectorOffset(int sec) {
            if (sec < 0) return -1;
            long off = ((long) sec + 1L) * (long) sectorSize;
            if (off < 0 || off >= data.length) return -1;
            return (int) off;
        }

        private byte[] readChain(int startSec, int maxLen) {
            int limit = (maxLen > 0) ? Math.min(maxLen, MAX_OLE_STREAM_BYTES) : MAX_OLE_STREAM_BYTES;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int sec = startSec;
            Set<Integer> seen = new HashSet<>();
            while (sec >= 0 && sec < fat.length && seen.add(sec)) {
                int off = sectorOffset(sec);
                if (off < 0 || off >= data.length) break;
                int len = Math.min(sectorSize, data.length - off);
                len = Math.min(len, limit - baos.size());
                if (len <= 0) break;
                baos.write(data, off, len);
                if (baos.size() >= limit) break;
                sec = fat[sec];
            }
            return baos.toByteArray();
        }

        private byte[] readMiniChain(int startSec, int maxLen) {
            if (maxLen <= 0) return new byte[0];
            int limit = Math.min(maxLen, MAX_OLE_STREAM_BYTES);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int sec = startSec;
            Set<Integer> seen = new HashSet<>();
            while (sec >= 0 && sec < miniFat.length && seen.add(sec)) {
                long offLong = (long) sec * (long) miniSectorSize;
                if (offLong < 0 || offLong >= miniStream.length) break;
                int off = (int) offLong;
                int len = Math.min(miniSectorSize, miniStream.length - off);
                len = Math.min(len, limit - baos.size());
                if (len <= 0) break;
                baos.write(miniStream, off, len);
                if (baos.size() >= limit) break;
                sec = miniFat[sec];
            }
            return baos.toByteArray();
        }
    }

    // =========================================================================
    // Shared Helpers
    // =========================================================================
    private static String rowsToCards(List<List<String>> rows) {
        if (rows.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        List<String> headers = rows.get(0);
        if (rows.size() == 1) {
            for (String h : headers) if (!h.isEmpty()) sb.append("- ").append(h).append("\n");
            return sb.toString();
        }
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            boolean hasAny = false;
            for (String c : row) if (!c.trim().isEmpty()) { hasAny = true; break; }
            if (!hasAny) continue;
            sb.append("---\n");
            for (int c = 0; c < row.size(); c++) {
                String val = row.get(c).trim();
                if (val.isEmpty()) continue;
                String h = (c < headers.size() && !headers.get(c).trim().isEmpty())
                    ? headers.get(c).trim()
                    : ("Cột " + (c + 1));
                sb.append("- **").append(h).append(":** ").append(val).append("\n");
            }
        }
        return sb.toString();
    }

    private static Map<String, String> parseRels(byte[] relXml, String basePrefix) {
        Map<String, String> map = new HashMap<>();
        if (relXml == null) return map;
        try {
            XmlPullParser p = newParser(new String(relXml, StandardCharsets.UTF_8));
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "Relationship".equals(p.getName())) {
                    String id = attrVal(p, "Id");
                    String target = attrVal(p, "Target");
                    if (!id.isEmpty() && !target.isEmpty()) {
                        while (target.startsWith("/")) target = target.substring(1);
                        if (!target.startsWith(basePrefix)) target = basePrefix + target;
                        map.put(id, target);
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
        return map;
    }

    private static Map<String, byte[]> readZipEntries(byte[] data) throws Exception {
        Map<String, byte[]> map = new HashMap<>();
        int entries = 0;
        int totalBytes = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ZIP_ENTRIES) {
                    throw new Exception("File ZIP có quá nhiều mục (> " + MAX_ZIP_ENTRIES + ")");
                }
                if (!entry.isDirectory()) {
                    String n = entry.getName();
                    if (n.endsWith(".xml") || n.endsWith(".rels")) {
                        int remaining = MAX_ZIP_TOTAL_BYTES - totalBytes;
                        if (remaining <= 0) {
                            throw new Exception("Nội dung XML giải nén vượt giới hạn 16 MB");
                        }
                        byte[] bytes = readAllBytesCapped(zis, remaining, "Nội dung XML giải nén vượt giới hạn 16 MB");
                        totalBytes += bytes.length;
                        map.put(n, bytes);
                    }
                }
            }
        }
        return map;
    }

    private static boolean isZip(byte[] b) {
        return b.length >= 4 && b[0] == 0x50 && b[1] == 0x4B && (b[2] == 0x03 || b[2] == 0x05);
    }

    private static boolean isRtf(byte[] b) {
        int i = 0;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;
        while (i < b.length && (b[i] == ' ' || b[i] == '\t' || b[i] == '\r' || b[i] == '\n')) i++;
        if (i + 5 > b.length) return false;
        return b[i] == '{' && b[i + 1] == '\\' && b[i + 2] == 'r' && b[i + 3] == 't' && b[i + 4] == 'f';
    }

    private static boolean isOle2(byte[] b) {
        return b.length >= 8 && (b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF
            && (b[2] & 0xFF) == 0x11 && (b[3] & 0xFF) == 0xE0;
    }

    private static String decodeBestText(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, StandardCharsets.UTF_8);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        }
        return new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        return readAllBytesCapped(in, MAX_INPUT_BYTES, "Tệp quá lớn (> 24 MB)");
    }

    private static byte[] readAllBytesCapped(InputStream in, int maxBytes, String errMsg) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new Exception(errMsg);
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static XmlPullParser newParser(String xml) throws Exception {
        XmlPullParserFactory f = XmlPullParserFactory.newInstance();
        f.setNamespaceAware(true);
        XmlPullParser p = f.newPullParser();
        p.setInput(new StringReader(xml));
        return p;
    }

    private static String readNestedText(XmlPullParser p, String endTag) throws Exception {
        StringBuilder sb = new StringBuilder();
        int ev = p.next();
        while (ev != XmlPullParser.END_DOCUMENT && !(ev == XmlPullParser.END_TAG && endTag.equals(p.getName()))) {
            if (ev == XmlPullParser.TEXT) sb.append(p.getText());
            else if (ev == XmlPullParser.START_TAG && "s".equals(p.getName())) sb.append(" ");
            else if (ev == XmlPullParser.START_TAG && "tab".equals(p.getName())) sb.append(" ");
            else if (ev == XmlPullParser.START_TAG && "line-break".equals(p.getName())) sb.append("\n");
            if (ev != XmlPullParser.END_DOCUMENT) ev = p.next();
        }
        return sb.toString();
    }

    private static String escapeDelim(String d) {
        if ("{".equals(d)) return "\\{";
        if ("}".equals(d)) return "\\}";
        if ("(".equals(d) || ")".equals(d) || "[".equals(d) || "]".equals(d) || "|".equals(d)) return d;
        return ".";
    }

    private static String mapMathText(String s) {
        return s.replace("−", "-")
                .replace("×", "\\times ")
                .replace("÷", "\\div ")
                .replace("±", "\\pm ")
                .replace("≤", "\\leq ")
                .replace("≥", "\\geq ")
                .replace("≠", "\\neq ")
                .replace("≈", "\\approx ")
                .replace("→", "\\to ")
                .replace("⇒", "\\Rightarrow ")
                .replace("⇔", "\\Leftrightarrow ")
                .replace("∞", "\\infty ");
    }

    private static String attrVal(XmlPullParser p, String key) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            if (key.equals(p.getAttributeName(i))) return p.getAttributeValue(i);
        }
        return "";
    }

    private static String readTagText(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        int ev = p.next();
        while (ev == XmlPullParser.TEXT) {
            sb.append(p.getText());
            ev = p.next();
        }
        return sb.toString();
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }
    private static int i32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
             | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
    private static long u32(byte[] b, int o) {
        return i32(b, o) & 0xFFFFFFFFL;
    }
    private static long i64(byte[] b, int o) {
        return (i32(b, o) & 0xFFFFFFFFL) | (((long) i32(b, o + 4)) << 32);
    }
}
