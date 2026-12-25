import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;

/**
 * Generates pixel-crisp VLW smooth fonts (big-endian format matching M5GFX/LovyanGFX)
 * containing full ASCII, Vietnamese (Latin-1 + Ext + Ext-Additional 0x1EA0..0x1EF9),
 * Greek letters, and mathematical symbols, emitted as C PROGMEM header files.
 */
public class FontGen {

    static class GlyphEntry {
        int unicode;
        int width;
        int height;
        int gxAdvance;
        int dY; // signed: baseline - bitmapTop (positive upward)
        int dX; // signed: bitmapLeft - cursorX
        byte[] alpha;
    }

    public static void main(String[] args) throws Exception {
        String outDir = args.length > 0 ? args[0] : "d:/Stick S3 Print/StickS3MathReader";
        Files.createDirectories(Paths.get(outDir));

        List<Font> baseFonts = new ArrayList<>();
        addFont(baseFonts, "C:/Windows/Fonts/segoeui.ttf");
        addFontsFromCollection(baseFonts, "C:/Windows/Fonts/cambria.ttc");
        addFont(baseFonts, "C:/Windows/Fonts/seguisym.ttf");
        addFont(baseFonts, "C:/Windows/Fonts/arial.ttf");

        if (baseFonts.isEmpty()) {
            throw new IllegalStateException("No Windows fonts loaded!");
        }
        System.out.println("Loaded base fonts:");
        for (Font f : baseFonts) {
            System.out.println("  - " + f.getFontName());
        }

        int[] codepoints = buildCodepointSet();
        System.out.println("Total target codepoints: " + codepoints.length);

        int[] sizes = { 10, 11, 13, 15, 18 };
        for (int sz : sizes) {
            String headerName = String.format("font_%d.h", sz);
            String arrayName = String.format("FONT_%d_VLW", sz);
            Path outPath = Paths.get(outDir, headerName);
            generateFont(baseFonts, codepoints, sz, arrayName, outPath);
        }
    }

    static void addFont(List<Font> list, String path) {
        try {
            File f = new File(path);
            if (f.exists()) {
                list.add(Font.createFont(Font.TRUETYPE_FONT, f));
            }
        } catch (Exception e) {
            System.err.println("Warning: failed to load " + path + ": " + e.getMessage());
        }
    }

    static void addFontsFromCollection(List<Font> list, String path) {
        try {
            File f = new File(path);
            if (f.exists()) {
                Font[] fonts = Font.createFonts(f);
                for (Font font : fonts) {
                    list.add(font);
                }
            }
        } catch (Exception e) {
            System.err.println("Warning: failed to load collection " + path + ": " + e.getMessage());
        }
    }

    static int[] buildCodepointSet() {
        TreeSet<Integer> set = new TreeSet<>();

        // Basic ASCII
        for (int c = 0x0020; c <= 0x007E; c++) set.add(c);

        // Latin-1 Supplement (Vietnamese chars + ± × ÷ ° · ¹ ² ³ ¼ ½ ¾ « »)
        for (int c = 0x00A0; c <= 0x00FF; c++) {
            if (c == 0x00AD) continue; // skip soft hyphen
            set.add(c);
        }

        // Vietnamese Latin Extended-A & B
        int[] viExt = {
            0x0102, 0x0103, // Ă ă
            0x0110, 0x0111, // Đ đ
            0x0128, 0x0129, // Ĩ ĩ
            0x0168, 0x0169, // Ũ ũ
            0x01A0, 0x01A1, // Ơ ơ
            0x01AF, 0x01B0  // Ư ư
        };
        for (int c : viExt) set.add(c);

        // Vietnamese Latin Extended Additional (all precomposed tone+vowel glyphs)
        for (int c = 0x1EA0; c <= 0x1EF9; c++) set.add(c);

        // General Punctuation
        int[] punct = {
            0x2013, 0x2014, // – —
            0x2018, 0x2019, // ‘ ’
            0x201C, 0x201D, // “ ”
            0x2022, 0x2026, // • …
            0x2030,         // ‰
            0x2032, 0x2033  // ′ ″
        };
        for (int c : punct) set.add(c);

        // Greek Uppercase & Lowercase
        for (int c = 0x0391; c <= 0x03A9; c++) {
            if (c == 0x03A2) continue;
            set.add(c);
        }
        for (int c = 0x03B1; c <= 0x03C9; c++) set.add(c);
        set.add(0x03D1); // ϑ
        set.add(0x03D5); // ϕ
        set.add(0x03F5); // ϵ

        // Blackboard bold, arrows, math operators, geometric symbols
        int[] mathSyms = {
            0x2102, // ℂ
            0x2115, // ℕ
            0x211A, // ℚ
            0x211D, // ℝ
            0x2124, // ℤ
            0x2190, 0x2191, 0x2192, 0x2193, 0x2194, // ← ↑ → ↓ ↔
            0x21D2, 0x21D4, // ⇒ ⇔
            0x2200, // ∀
            0x2202, // ∂
            0x2203, // ∃
            0x2205, // ∅
            0x2207, // ∇
            0x2208, 0x2209, // ∈ ∉
            0x220F, // ∏
            0x2211, // ∑
            0x2212, // −
            0x2213, // ∓
            0x2219, // ∙
            0x221A, // √
            0x221D, // ∝
            0x221E, // ∞
            0x2220, // ∠
            0x2225, // ∥
            0x2227, 0x2228, // ∧ ∨
            0x2229, 0x222A, // ∩ ∪
            0x222B, // ∫
            0x2234, 0x2235, // ∴ ∵
            0x223C, // ∼
            0x2243, // ≃
            0x2245, // ≅
            0x2248, // ≈
            0x2260, // ≠
            0x2261, // ≡
            0x2264, 0x2265, // ≤ ≥
            0x226A, 0x226B, // ≪ ≫
            0x2282, 0x2283, 0x2286, 0x2287, // ⊂ ⊃ ⊆ ⊇
            0x2295, 0x2297, // ⊕ ⊗
            0x22A5, // ⊥
            0x22C5, // ⋅
            0x25A1, // □
            0x25B3, // △
            0x2605  // ★
        };
        for (int c : mathSyms) set.add(c);

        // Keep strictly BMP (VLW stores uint16_t unicode)
        int[] arr = new int[set.size()];
        int i = 0;
        for (int cp : set) {
            if (cp > 0xFFFF) continue;
            arr[i++] = cp;
        }
        return Arrays.copyOf(arr, i);
    }

    static Font pickFont(List<Font> baseFonts, int cp, float size) {
        // Prefer Segoe UI for normal text/Latin/Vietnamese/Greek;
        // prefer Cambria Math for math symbols/blackboard bold if Segoe UI lacks it.
        for (Font base : baseFonts) {
            if (base.canDisplay(cp)) {
                return base.deriveFont(Font.PLAIN, size);
            }
        }
        return null;
    }

    static boolean isTallMathSymbol(int cp) {
        return cp == 0x2211 || cp == 0x220F || cp == 0x222B || cp == 0x221A;
    }

    static void generateFont(List<Font> baseFonts, int[] codepoints, int pxSize, String arrayName, Path outPath) throws Exception {
        int canvasW = pxSize * 4 + 24;
        int canvasH = pxSize * 4 + 24;
        int originX = pxSize + 8;
        int originY = pxSize * 2 + 8;

        BufferedImage img = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        FontRenderContext frc = g.getFontRenderContext();

        Font primary = baseFonts.get(0).deriveFont(Font.PLAIN, (float) pxSize);
        FontMetrics pfm = g.getFontMetrics(primary);

        // Compute clean ascent/descent for 'd' and 'p' as VLW header specifies
        int headerAscent = pfm.getAscent();
        int headerDescent = pfm.getDescent();

        List<GlyphEntry> glyphs = new ArrayList<>(codepoints.length);
        List<Integer> missing = new ArrayList<>();

        int maxDySeen = 0;
        int maxDescSeen = 0;

        for (int cp : codepoints) {
            // Keep inline ∑ ∏ ∫ √ compact so they never bloat line height for prose
            float renderSize = isTallMathSymbol(cp) ? Math.max(8f, pxSize * 0.85f) : (float) pxSize;
            Font font = pickFont(baseFonts, cp, renderSize);
            if (font == null) {
                missing.add(cp);
                continue;
            }

            GlyphEntry entry = new GlyphEntry();
            entry.unicode = cp;

            String s = new String(Character.toChars(cp));
            GlyphVector gv = font.createGlyphVector(frc, s);
            float advF = gv.getGlyphMetrics(0).getAdvanceX();
            int adv = Math.max(1, Math.round(advF));
            entry.gxAdvance = adv;

            if (cp == 0x0020 || cp == 0x00A0) {
                entry.width = 0;
                entry.height = 0;
                entry.dX = 0;
                entry.dY = 0;
                entry.alpha = new byte[0];
                glyphs.add(entry);
                continue;
            }

            // Clear image
            g.setComposite(AlphaComposite.Clear);
            g.fillRect(0, 0, canvasW, canvasH);
            g.setComposite(AlphaComposite.SrcOver);
            g.setColor(Color.WHITE);
            g.setFont(font);
            g.drawString(s, originX, originY);

            int minX = canvasW, minY = canvasH, maxX = -1, maxY = -1;
            int[] rawAlpha = new int[canvasW * canvasH];
            for (int y = 0; y < canvasH; y++) {
                for (int x = 0; x < canvasW; x++) {
                    int argb = img.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    if (a > 0) {
                        // Crispness gamma curve: slightly gentler on small sizes so stacked
                        // Vietnamese diacritics keep clean separation between vowel & tone mark
                        double gamma = (pxSize <= 13) ? 0.90 : 0.82;
                        int boosted = (int) Math.round(Math.pow(a / 255.0, gamma) * 255.0);
                        int floor = (pxSize <= 13) ? 14 : 10;
                        if (boosted < floor) boosted = 0;
                        if (boosted > 255) boosted = 255;
                        a = boosted;
                    }
                    rawAlpha[y * canvasW + x] = a;
                    if (a > 0) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }

            if (maxX < minX || maxY < minY) {
                entry.width = 0;
                entry.height = 0;
                entry.dX = 0;
                entry.dY = 0;
                entry.alpha = new byte[0];
            } else {
                int w = maxX - minX + 1;
                int h = maxY - minY + 1;
                entry.width = w;
                entry.height = h;
                entry.dX = Math.max(-127, Math.min(127, minX - originX));
                entry.dY = originY - minY; // positive upward from baseline
                entry.alpha = new byte[w * h];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        entry.alpha[y * w + x] = (byte) rawAlpha[(minY + y) * canvasW + (minX + x)];
                    }
                }
                if (cp == 'd') headerAscent = entry.dY;
                if (cp == 'p') headerDescent = entry.height - entry.dY;
                if (entry.dY > maxDySeen) maxDySeen = entry.dY;
                if ((entry.height - entry.dY) > maxDescSeen) maxDescSeen = entry.height - entry.dY;
            }
            glyphs.add(entry);
        }

        g.dispose();

        // Ensure glyphs are strictly sorted ascending by unicode codepoint
        glyphs.sort(Comparator.comparingInt(e -> e.unicode));

        // Build big-endian VLW byte stream matching M5GFX lgfx_fonts.cpp
        ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
        DataOutputStream dos = new DataOutputStream(baos);

        int yAdvance = Math.max(pxSize, Math.max(headerAscent, maxDySeen) + Math.max(headerDescent, maxDescSeen));

        // 24-byte header (6 x uint32 big-endian)
        dos.writeInt(glyphs.size());           // [0] gCount
        dos.writeInt(11);                      // [1] version (0x0B)
        dos.writeInt(yAdvance);                // [2] yAdvance
        dos.writeInt(0);                       // [3] mboxY (unused)
        dos.writeInt(Math.max(1, headerAscent));   // [4] ascent
        dos.writeInt(Math.max(1, headerDescent));  // [5] descent

        // 28-byte glyph metric entries (7 x uint32 big-endian)
        for (GlyphEntry e : glyphs) {
            dos.writeInt(e.unicode);   // [0] unicode
            dos.writeInt(e.height);    // [1] height
            dos.writeInt(e.width);     // [2] width
            dos.writeInt(e.gxAdvance); // [3] gxAdvance
            dos.writeInt(e.dY);        // [4] dY (signed, baseline - top)
            dos.writeInt(e.dX);        // [5] dX (signed, left - cursorX)
            dos.writeInt(0);           // [6] padding
        }

        // Raw 8-bit alpha pixel data
        for (GlyphEntry e : glyphs) {
            dos.write(e.alpha);
        }
        dos.flush();

        byte[] data = baos.toByteArray();

        // Write C header
        StringBuilder sb = new StringBuilder(data.length * 5 + 512);
        String guard = arrayName + "_H_";
        sb.append("#pragma once\n");
        sb.append("#ifndef ").append(guard).append("\n");
        sb.append("#define ").append(guard).append("\n\n");
        sb.append("#include <stdint.h>\n");
        sb.append("#include <stddef.h>\n");
        sb.append("#include <pgmspace.h>\n\n");
        sb.append("// Auto-generated by tools/FontGen.java\n");
        sb.append(String.format("// Size: %dpx | Glyphs: %d | maxAscent: %d | maxDescent: %d | yAdvance: %d | Bytes: %d\n",
                pxSize, glyphs.size(), Math.max(headerAscent, maxDySeen), Math.max(headerDescent, maxDescSeen), yAdvance, data.length));
        sb.append("const uint8_t ").append(arrayName).append("[] PROGMEM = {\n");
        for (int i = 0; i < data.length; i++) {
            if (i % 16 == 0) sb.append("  ");
            sb.append(String.format("0x%02X", data[i] & 0xFF));
            if (i + 1 < data.length) sb.append(',');
            if (i % 16 == 15 || i + 1 == data.length) sb.append('\n');
            else sb.append(' ');
        }
        sb.append("};\n");
        sb.append("const size_t ").append(arrayName).append("_LEN = sizeof(").append(arrayName).append(");\n\n");
        sb.append("#endif\n");

        Files.writeString(outPath, sb.toString(), StandardCharsets.UTF_8);

        System.out.printf("Generated %s: %d glyphs, maxAsc=%d, maxDesc=%d, yAdv=%d, %d bytes (%.1f KB)%s%n",
                outPath.getFileName(), glyphs.size(), Math.max(headerAscent, maxDySeen), Math.max(headerDescent, maxDescSeen),
                yAdvance, data.length, data.length / 1024.0,
                missing.isEmpty() ? "" : " MISSING=" + missing.size());
        if (!missing.isEmpty()) {
            for (int m : missing) System.out.printf("  MISSING U+%04X%n", m);
        }
    }
}
