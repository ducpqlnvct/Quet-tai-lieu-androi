package vn.quettailieu.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Ghi PDF: mỗi trang một ảnh phủ kín + lớp chữ ẩn (chọn, tìm kiếm được), kiểu Tesseract. */
public final class PdfWriter implements Closeable {
    /** Một từ: gốc chân chữ bên trái (px, gốc trên-trái), bề rộng, chiều cao, góc nghiêng (radian, chiều kim đồng hồ). */
    public static final class Word {
        public final String text; public final double x, y, w, h, angle;
        public Word(String t, double x, double y, double w, double h, double angle) { text = t; this.x = x; this.y = y; this.w = w; this.h = h; this.angle = angle; }
    }

    private final OutputStream out;
    private long pos = 0;
    private final List<Long> off = new ArrayList<>();
    private final List<Integer> pages = new ArrayList<>();
    private static final int CATALOG = 1, PAGES = 2, FONT = 3, CID = 4, MAP = 5, TOUNI = 6, DESC = 7, FILE = 8, INFO = 9;

    public PdfWriter(OutputStream o, byte[] glyphlessTtf, String title) throws IOException {
        out = new BufferedOutputStream(o, 1 << 16);
        for (int i = 0; i <= INFO; i++) off.add(0L);
        raw("%PDF-1.5\n%\u00e2\u00e3\u00cf\u00d3\n");
        obj(FONT, "<</Type/Font/Subtype/Type0/BaseFont/GlyphLessFont/Encoding/Identity-H/DescendantFonts[" + CID + " 0 R]/ToUnicode " + TOUNI + " 0 R>>");
        obj(CID, "<</Type/Font/Subtype/CIDFontType2/BaseFont/GlyphLessFont/CIDToGIDMap " + MAP + " 0 R/CIDSystemInfo<</Registry(Adobe)/Ordering(Identity)/Supplement 0>>/FontDescriptor " + DESC + " 0 R/DW 500>>");
        byte[] m = new byte[131072];
        for (int i = 1; i < m.length; i += 2) m[i] = 1;
        stream(MAP, "/Filter/FlateDecode", deflate(m));
        StringBuilder tu = new StringBuilder("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CIDSystemInfo <</Registry (Adobe) /Ordering (UCS) /Supplement 0>> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        // mỗi khoảng chỉ được đổi byte cuối
        for (int b = 0; b < 256; b += 100) {
            int n = Math.min(100, 256 - b);
            tu.append(n).append(" beginbfrange\n");
            for (int i = b; i < b + n; i++) tu.append(String.format(Locale.US, "<%02X00> <%02XFF> <%02X00>\n", i, i, i));
            tu.append("endbfrange\n");
        }
        tu.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n");
        stream(TOUNI, "/Filter/FlateDecode", deflate(tu.toString().getBytes(StandardCharsets.US_ASCII)));
        obj(DESC, "<</Type/FontDescriptor/FontName/GlyphLessFont/Flags 5/FontBBox[0 0 500 1000]/Ascent 1000/Descent -1/CapHeight 1000/ItalicAngle 0/StemV 80/FontFile2 " + FILE + " 0 R>>");
        stream(FILE, "/Length1 " + glyphlessTtf.length + "/Filter/FlateDecode", deflate(glyphlessTtf));
        obj(INFO, "<</Title<FEFF" + hex(title) + ">/Producer(Quet Tai Lieu)>>");
    }

    /** Trang ảnh JPEG. gray: ảnh 1 kênh. */
    public void addJpeg(byte[] jpeg, int w, int h, boolean gray, List<Word> words) throws IOException {
        page("/Filter/DCTDecode/BitsPerComponent 8/ColorSpace/" + (gray ? "DeviceGray" : "DeviceRGB"), jpeg, w, h, words);
    }

    /** Trang đen trắng 1 bit, data: mỗi điểm 1 byte (0 đen, khác 0 trắng). */
    public void addBw(byte[] data, int w, int h, List<Word> words) throws IOException {
        int rb = (w + 7) / 8;
        byte[] p = new byte[(rb + 1) * h];
        byte[] prev = new byte[rb], cur = new byte[rb];
        for (int y = 0; y < h; y++) {
            Arrays.fill(cur, (byte) 0);
            for (int x = 0; x < w; x++) if (data[y * w + x] != 0) cur[x >> 3] |= (byte) (0x80 >> (x & 7));
            int o = y * (rb + 1);
            p[o] = 2; // PNG Up
            for (int i = 0; i < rb; i++) p[o + 1 + i] = (byte) (cur[i] - prev[i]);
            byte[] t = prev; prev = cur; cur = t;
        }
        page("/Filter/FlateDecode/DecodeParms<</Predictor 15/Colors 1/BitsPerComponent 1/Columns " + w + ">>/BitsPerComponent 1/ColorSpace/DeviceGray", deflate(p), w, h, words);
    }

    private void page(String img, byte[] data, int w, int h, List<Word> words) throws IOException {
        // Khổ giấy: gần tỷ lệ A4 thì đúng A4, khác thì cạnh dài 297 mm.
        double lp = 841.89, sp = 595.28, pw, ph, r = w / (double) h;
        if (Math.abs(r / (sp / lp) - 1) < 0.02) { pw = sp; ph = lp; }
        else if (Math.abs(r / (lp / sp) - 1) < 0.02) { pw = lp; ph = sp; }
        else if (h >= w) { ph = lp; pw = lp * r; } else { pw = lp; ph = lp / r; }
        int im = alloc(), ct = alloc(), pg = alloc();
        stream(im, "/Type/XObject/Subtype/Image/Width " + w + "/Height " + h + img, data);
        StringBuilder s = new StringBuilder();
        s.append("q ").append(f(pw)).append(" 0 0 ").append(f(ph)).append(" 0 0 cm /I Do Q\n");
        if (words != null && !words.isEmpty()) {
            double kx = pw / w, ky = ph / h;
            s.append("BT 3 Tr\n");
            for (Word d : words) {
                if (d.text.isEmpty() || d.w <= 0 || d.h <= 0) continue;
                String t = d.text + " ";
                double fs = Math.max(1, d.h * ky), c = Math.cos(d.angle), n = Math.sin(-d.angle);
                double ww = Math.max(d.w * 0.7, d.w - d.h * 0.18); // chừa khe giữa các từ để phần mềm đọc PDF nhận ra dấu cách
                double tz = 100.0 * ww * kx / (d.text.length() * 0.5 * fs);
                s.append("/F ").append(f(fs)).append(" Tf ").append(f(tz)).append(" Tz ")
                 .append(f(c)).append(' ').append(f(n)).append(' ').append(f(-n)).append(' ').append(f(c)).append(' ')
                 .append(f(d.x * kx)).append(' ').append(f(ph - d.y * ky)).append(" Tm <").append(hex(t)).append("> Tj\n");
            }
            s.append("ET\n");
        }
        stream(ct, "/Filter/FlateDecode", deflate(s.toString().getBytes(StandardCharsets.US_ASCII)));
        obj(pg, "<</Type/Page/Parent " + PAGES + " 0 R/MediaBox[0 0 " + f(pw) + " " + f(ph) + "]/Contents " + ct + " 0 R/Resources<</XObject<</I " + im + " 0 R>>/Font<</F " + FONT + " 0 R>>>>>>");
        pages.add(pg);
    }

    @Override public void close() throws IOException {
        StringBuilder k = new StringBuilder();
        for (int p : pages) k.append(p).append(" 0 R ");
        obj(PAGES, "<</Type/Pages/Count " + pages.size() + "/Kids[" + k + "]>>");
        obj(CATALOG, "<</Type/Catalog/Pages " + PAGES + " 0 R>>");
        long x = pos;
        StringBuilder s = new StringBuilder("xref\n0 " + off.size() + "\n0000000000 65535 f \n");
        for (int i = 1; i < off.size(); i++) s.append(String.format(Locale.US, "%010d 00000 n \n", off.get(i)));
        s.append("trailer\n<</Size ").append(off.size()).append("/Root 1 0 R/Info ").append(INFO).append(" 0 R>>\nstartxref\n").append(x).append("\n%%EOF\n");
        raw(s.toString());
        out.close();
    }

    private int alloc() { off.add(0L); return off.size() - 1; }
    private void obj(int id, String body) throws IOException { off.set(id, pos); raw(id + " 0 obj\n" + body + "\nendobj\n"); }
    private void stream(int id, String dict, byte[] d) throws IOException {
        off.set(id, pos);
        raw(id + " 0 obj\n<<" + dict + "/Length " + d.length + ">>\nstream\n");
        out.write(d); pos += d.length;
        raw("\nendstream\nendobj\n");
    }
    private void raw(String s) throws IOException { byte[] b = s.getBytes(StandardCharsets.ISO_8859_1); out.write(b); pos += b.length; }
    private static String f(double v) { return String.format(Locale.US, "%.3f", v); }
    private static String hex(String s) { StringBuilder b = new StringBuilder(); for (char c : s.toCharArray()) b.append(String.format(Locale.US, "%04X", (int) c)); return b.toString(); }
    private static byte[] deflate(byte[] d) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(d.length / 4 + 64);
        Deflater df = new Deflater(9);
        try (DeflaterOutputStream o = new DeflaterOutputStream(b, df)) { o.write(d); }
        df.end();
        return b.toByteArray();
    }
}
