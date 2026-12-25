import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.regex.*;

/**
 * Parses the ACTUAL generated C header VLW byte arrays (font_10.h .. font_18.h)
 * using the exact same decoding math as M5GFX VLWfont::loadFont & drawChar,
 * and renders a 240x135 preview (+ 3x nearest-neighbor zoom) to verify crispness,
 * Vietnamese diacritics, baseline alignment, and simulated 2D math formulas.
 */
public class VerifyFonts {

    static class Glyph {
        int unicode, h, w, xAdv, dY, dX, offset;
    }

    static class ParsedVLW {
        byte[] raw;
        int gCount, yAdvance, ascent, descent, maxAscent, maxDescent;
        Map<Integer, Glyph> map = new HashMap<>();

        static int readBE32(byte[] b, int off) {
            return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                 | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
        }

        static ParsedVLW loadFromHeader(Path p) throws Exception {
            String text = Files.readString(p, StandardCharsets.UTF_8);
            Pattern pat = Pattern.compile("0x([0-9A-Fa-f]{2})");
            Matcher m = pat.matcher(text);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            while (m.find()) {
                baos.write(Integer.parseInt(m.group(1), 16));
            }
            byte[] b = baos.toByteArray();

            ParsedVLW f = new ParsedVLW();
            f.raw = b;
            f.gCount = readBE32(b, 0);
            int ver = readBE32(b, 4);
            f.yAdvance = readBE32(b, 8);
            f.ascent = Math.abs(readBE32(b, 16));
            f.descent = Math.abs(readBE32(b, 20));
            f.maxAscent = f.ascent;
            f.maxDescent = f.descent;

            int bmpPtr = 24 + f.gCount * 28;
            int prevUni = -1;
            for (int i = 0; i < f.gCount; i++) {
                int off = 24 + i * 28;
                Glyph g = new Glyph();
                g.unicode = readBE32(b, off);
                if (g.unicode <= prevUni) {
                    throw new IllegalStateException("Glyphs not strictly sorted at index " + i);
                }
                prevUni = g.unicode;
                g.h = readBE32(b, off + 4);
                g.w = readBE32(b, off + 8);
                g.xAdv = readBE32(b, off + 12);
                g.dY = (short) readBE32(b, off + 16);
                g.dX = (byte) readBE32(b, off + 20);
                g.offset = bmpPtr;
                bmpPtr += g.w * g.h;
                if ((g.unicode > 0xFF) || ((g.unicode > 0x20) && (g.unicode < 0xA0) && (g.unicode != 0x7F))) {
                    if (f.maxAscent < g.dY) f.maxAscent = g.dY;
                    if (f.maxDescent < (g.h - g.dY)) f.maxDescent = g.h - g.dY;
                }
                f.map.put(g.unicode, g);
            }
            if (bmpPtr != b.length) {
                throw new IllegalStateException(p.getFileName() + ": expected " + bmpPtr + " bytes, got " + b.length);
            }
            f.yAdvance = f.maxAscent + f.maxDescent;
            System.out.printf("Verified %s (v%d): %d glyphs, maxAsc=%d, maxDesc=%d, yAdv=%d, %d bytes OK%n",
                    p.getFileName(), ver, f.gCount, f.maxAscent, f.maxDescent, f.yAdvance, b.length);
            return f;
        }

        int measure(String s) {
            int w = 0;
            for (int i = 0; i < s.length(); i++) {
                int cp = s.codePointAt(i);
                Glyph g = map.get(cp);
                w += (g != null) ? g.xAdv : (yAdvance * 2 / 7);
            }
            return w;
        }

        void drawAtBaseline(BufferedImage img, String s, int x, int baselineY, int fgRgb) {
            int fgR = (fgRgb >> 16) & 0xFF;
            int fgG = (fgRgb >> 8) & 0xFF;
            int fgB = fgRgb & 0xFF;
            int cx = x;
            for (int i = 0; i < s.length(); i++) {
                int cp = s.codePointAt(i);
                Glyph g = map.get(cp);
                if (g == null) {
                    cx += yAdvance * 2 / 7;
                    continue;
                }
                if (cp != 0x20 && g.w > 0 && g.h > 0) {
                    int gx = cx + g.dX;
                    int gy = baselineY - g.dY;
                    for (int row = 0; row < g.h; row++) {
                        int py = gy + row;
                        if (py < 0 || py >= img.getHeight()) continue;
                        for (int col = 0; col < g.w; col++) {
                            int px = gx + col;
                            if (px < 0 || px >= img.getWidth()) continue;
                            int a = raw[g.offset + row * g.w + col] & 0xFF;
                            if (a == 0) continue;
                            int bg = img.getRGB(px, py);
                            int bgR = (bg >> 16) & 0xFF;
                            int bgG = (bg >> 8) & 0xFF;
                            int bgB = bg & 0xFF;
                            int p = 1 + a;
                            int r = (fgR * p + bgR * (257 - p)) >> 8;
                            int gr = (fgG * p + bgG * (257 - p)) >> 8;
                            int b = (fgB * p + bgB * (257 - p)) >> 8;
                            img.setRGB(px, py, 0xFF000000 | (r << 16) | (gr << 8) | b);
                        }
                    }
                }
                cx += g.xAdv;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get("d:/Stick S3 Print/StickS3MathReader");
        ParsedVLW f10 = ParsedVLW.loadFromHeader(dir.resolve("font_10.h"));
        ParsedVLW f11 = ParsedVLW.loadFromHeader(dir.resolve("font_11.h"));
        ParsedVLW f13 = ParsedVLW.loadFromHeader(dir.resolve("font_13.h"));
        ParsedVLW f15 = ParsedVLW.loadFromHeader(dir.resolve("font_15.h"));
        ParsedVLW f18 = ParsedVLW.loadFromHeader(dir.resolve("font_18.h"));

        // Render 240x135 screen mockup (landscape M5StickS3)
        int W = 240, H = 135;
        BufferedImage screen = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        int bg = 0x10141A;
        int fg = 0xEEF2F7;
        int accent = 0x5EC2FF;
        int mathColor = 0xFFE082;
        Graphics2D g = screen.createGraphics();
        g.setColor(new Color(bg));
        g.fillRect(0, 0, W, H);
        // Subtle top bar
        g.setColor(new Color(0x1C2330));
        g.fillRect(0, 0, W, 16);

        f10.drawAtBaseline(screen, "M5StickS3 • 15px VLW • 1/1", 6, 12, 0x9FB3C8);

        // Vietnamese crisp text check
        f15.drawAtBaseline(screen, "Tiếng Việt sắc nét (15px):", 6, 34, accent);
        f15.drawAtBaseline(screen, "Ăă Ââ Đđ Êê Ôô Ơơ Ưư", 6, 54, fg);
        f13.drawAtBaseline(screen, "13px: ắằẳẵặ ếềểễệ ớờởỡợ ứừửữự ỷỹ", 6, 72, fg);
        f18.drawAtBaseline(screen, "18px: Nghiệm kép Δ ≥ 0", 6, 94, 0xA8E6CF);

        // Simulated 2D quadratic formula with crisp 1px fraction bar & vector radical
        int fx = 10;
        int axisY = 114;
        int baseY = axisY + 4;
        f15.drawAtBaseline(screen, "x =", fx, baseY, mathColor);
        fx += f15.measure("x =") + 4;

        String numLeft = "−b ± ";
        String radText = "b";
        String radExp = "2";
        String radRest = " − 4ac";
        int radInnerW = f13.measure(radText) + f10.measure(radExp) + f13.measure(radRest);
        int radW = 9 + radInnerW + 3;
        int numW = f13.measure(numLeft) + radW;
        int denW = f13.measure("2a");
        int fracW = Math.max(numW, denW) + 6;

        // Fraction bar
        g.setColor(new Color(mathColor));
        g.drawLine(fx, axisY, fx + fracW - 1, axisY);

        // Numerator
        int nx = fx + (fracW - numW) / 2;
        int nBase = axisY - 4;
        f13.drawAtBaseline(screen, numLeft, nx, nBase, mathColor);
        int rx = nx + f13.measure(numLeft);
        int rTop = nBase - 14;
        int rBot = nBase + 1;
        g.drawLine(rx, nBase - 4, rx + 2, nBase - 5);
        g.drawLine(rx + 2, nBase - 5, rx + 4, rBot);
        g.drawLine(rx + 4, rBot, rx + 8, rTop);
        g.drawLine(rx + 8, rTop, rx + radW - 1, rTop);
        g.drawLine(rx + radW - 1, rTop, rx + radW - 1, rTop + 2);
        int tx = rx + 9;
        f13.drawAtBaseline(screen, radText, tx, nBase, mathColor);
        tx += f13.measure(radText);
        f10.drawAtBaseline(screen, radExp, tx, nBase - 5, mathColor);
        tx += f10.measure(radExp);
        f13.drawAtBaseline(screen, radRest, tx, nBase, mathColor);

        // Denominator
        int dx = fx + (fracW - denW) / 2;
        f13.drawAtBaseline(screen, "2a", dx, axisY + 13, mathColor);

        g.dispose();

        // Output combined image: 1:1 on top-left + 3x nearest-neighbor zoom below
        int outW = W * 3;
        int outH = H + 12 + H * 3;
        BufferedImage out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
        Graphics2D og = out.createGraphics();
        og.setColor(new Color(0x282C34));
        og.fillRect(0, 0, outW, outH);
        og.drawImage(screen, 0, 0, W, H, null);
        og.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        og.drawImage(screen, 0, H + 12, W * 3, H * 3, null);
        og.dispose();

        Path outPng = Paths.get("d:/Stick S3 Print/tools/preview_font.png");
        ImageIO.write(out, "png", outPng.toFile());
        System.out.println("Wrote preview: " + outPng);
    }
}
