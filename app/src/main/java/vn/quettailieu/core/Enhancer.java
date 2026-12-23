package vn.quettailieu.core;

import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import java.util.*;

/** Nắn phẳng, san đều ánh sáng, làm trắng nền và làm nét chữ. */
public final class Enhancer {
    private Enhancer() {}

    public static final int ORIGINAL = 0, COLOR = 1, GRAY = 2, BW = 3;
    /** Cạnh dài tối đa: A4 ở 300 dpi. */
    public static final int MAX_LONG = 3508;

    public static Mat warp(Mat rgb, Point[] q) {
        double w = Math.max(DocDetector.dist(q[0], q[1]), DocDetector.dist(q[3], q[2]));
        double h = Math.max(DocDetector.dist(q[0], q[3]), DocDetector.dist(q[1], q[2]));
        double avg = (DocDetector.dist(q[0], q[1]) + DocDetector.dist(q[3], q[2])) / (DocDetector.dist(q[0], q[3]) + DocDetector.dist(q[1], q[2]));
        double ratio = realRatio(q, rgb.cols(), rgb.rows(), avg);
        // Gần khổ A4 (dọc/ngang) thì đưa đúng tỷ lệ A4.
        double a4 = 210.0 / 297.0;
        if (Math.abs(ratio / a4 - 1) < 0.12) ratio = a4;
        else if (Math.abs(ratio * a4 - 1) < 0.12) ratio = 1 / a4;
        if (w / h > ratio) h = w / ratio; else w = h * ratio;
        double s = Math.min(1.0, MAX_LONG / Math.max(w, h));
        w = Math.max(16, Math.round(w * s)); h = Math.max(16, Math.round(h * s));
        double e = Math.max(w, h) * 0.0018; // xén nhẹ để không dính viền bàn
        MatOfPoint2f a = new MatOfPoint2f(q);
        MatOfPoint2f b = new MatOfPoint2f(new Point(-e, -e), new Point(w - 1 + e, -e), new Point(w - 1 + e, h - 1 + e), new Point(-e, h - 1 + e));
        Mat t = Imgproc.getPerspectiveTransform(a, b), out = new Mat();
        Imgproc.warpPerspective(rgb, out, t, new Size(w, h), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE);
        a.release(); b.release(); t.release();
        return out;
    }

    /** Tỷ lệ rộng/cao thật của tờ giấy suy từ phối cảnh (Zhang & He); lỗi thì dùng tỷ lệ đo được. */
    static double realRatio(Point[] q, int iw, int ih, double fallback) {
        double u0 = iw / 2.0, v0 = ih / 2.0;
        double[] m1 = {q[0].x - u0, q[0].y - v0, 1}, m2 = {q[1].x - u0, q[1].y - v0, 1};
        double[] m3 = {q[3].x - u0, q[3].y - v0, 1}, m4 = {q[2].x - u0, q[2].y - v0, 1};
        double k2 = dot(cross(m1, m4), m3) / dot(cross(m2, m4), m3), k3 = dot(cross(m1, m4), m2) / dot(cross(m3, m4), m2);
        double[] n2 = {k2 * m2[0] - m1[0], k2 * m2[1] - m1[1], k2 - 1}, n3 = {k3 * m3[0] - m1[0], k3 * m3[1] - m1[1], k3 - 1};
        if (Math.abs(n2[2]) < 0.02 || Math.abs(n3[2]) < 0.02) return fallback;
        double f2 = -(n2[0] * n3[0] + n2[1] * n3[1]) / (n2[2] * n3[2]);
        double big = Math.max(iw, ih);
        if (!(f2 > 0.25 * big * big && f2 < 6 * big * big)) return fallback;
        double r = Math.sqrt(((n2[0] * n2[0] + n2[1] * n2[1]) / f2 + n2[2] * n2[2]) / ((n3[0] * n3[0] + n3[1] * n3[1]) / f2 + n3[2] * n3[2]));
        return r > fallback * 0.75 && r < fallback * 1.33 ? r : fallback;
    }

    /**
     * @param page ảnh RGB đã nắn. @param strength 0..100 độ sáng nền/đậm chữ (mặc định 50).
     * @return RGB (ORIGINAL, COLOR) hoặc 1 kênh (GRAY, BW)
     */
    public static Mat enhance(Mat page, int mode, int strength) {
        if (mode == ORIGINAL) return page.clone();
        Mat src = page;
        if (mode != COLOR) { src = new Mat(); Imgproc.cvtColor(page, src, Imgproc.COLOR_RGB2GRAY); }
        Mat bg = background(src);
        Mat flat = new Mat();
        Core.divide(src, bg, flat, 255.0);
        bg.release();
        if (src != page) src.release();

        // Khử nhiễu theo mức hạt thực đo: ảnh sáng gần như giữ nguyên, ảnh thiếu sáng làm mượt mạnh hơn.
        double noise = noiseLevel(flat);
        if (noise > 5) Imgproc.GaussianBlur(flat, flat, new Size(0, 0), Math.min(1.7, 0.55 + noise * 0.045));
        Mat dn = new Mat();
        Imgproc.bilateralFilter(flat, dn, 5, Math.max(20, Math.min(60, noise * 2)), 2);
        cleanPaper(dn, noise);
        flat.release();
        // Làm nét: bán kính theo kích thước trang.
        double sig = Math.max(1.0, Math.max(dn.cols(), dn.rows()) / 1900.0);
        Mat bl = new Mat(), sh = new Mat();
        Imgproc.GaussianBlur(dn, bl, new Size(0, 0), sig);
        double amt = 0.9;
        Core.addWeighted(dn, 1 + amt, bl, -amt, 0, sh);
        dn.release(); bl.release();

        double k = Math.max(0, Math.min(100, strength)) / 100.0;
        Mat g = new Mat();
        if (sh.channels() == 3) Imgproc.cvtColor(sh, g, Imgproc.COLOR_RGB2GRAY); else sh.copyTo(g);
        double ink = Math.min(150, percentile(g, 0.012));
        double lo = Math.max(0, ink * (0.55 + 0.7 * k)), hi = 246 - 34 * k;
        if (mode == BW) {
            Mat out = binarize(g, k);
            g.release(); sh.release();
            return out;
        }
        g.release();
        Mat lut = new Mat(1, 256, CvType.CV_8U);
        byte[] t = new byte[256];
        double gamma = 1.0 + 0.5 * k;
        for (int i = 0; i < 256; i++) {
            double v = Math.max(0, Math.min(1, (i - lo) / (hi - lo)));
            t[i] = (byte) Math.round(255 * Math.pow(v, gamma));
        }
        lut.put(0, 0, t);
        Mat out = new Mat();
        Core.LUT(sh, lut, out);
        sh.release(); lut.release();
        if (mode == COLOR) boostColor(out);
        return out;
    }

    /** Độ lệch chuẩn nhiễu (vùng nhiễu nhất của trang), đo trên các ô không có chữ. */
    static double noiseLevel(Mat flat) {
        Mat g = new Mat(), b = new Mat();
        if (flat.channels() == 3) Core.extractChannel(flat, g, 1); else flat.copyTo(g);
        Imgproc.GaussianBlur(g, b, new Size(0, 0), 2);
        List<Double> v = new ArrayList<>();
        int n = 48;
        MatOfDouble mu = new MatOfDouble(), sd = new MatOfDouble();
        for (int y = n; y + 2 * n < g.rows(); y += n * 3) for (int x = n; x + 2 * n < g.cols(); x += n * 3) {
            Rect r = new Rect(x, y, n, n);
            Mat br = b.submat(r);
            Core.meanStdDev(br, mu, sd);
            boolean paper = mu.get(0, 0)[0] > 200 && sd.get(0, 0)[0] < 7;
            br.release();
            if (!paper) continue;
            Mat gr = g.submat(r);
            Core.meanStdDev(gr, mu, sd);
            gr.release();
            v.add(sd.get(0, 0)[0]);
        }
        g.release(); b.release();
        if (v.size() < 5) return 4;
        Collections.sort(v);
        return v.get((int) (v.size() * 0.9));
    }

    /** Chỗ không có nét mực nào ở gần thì đưa hẳn về trắng, chuyển tiếp mềm quanh chữ. */
    private static void cleanPaper(Mat img, double noise) {
        Mat dark = new Mat();
        if (img.channels() == 3) {
            // kênh tối nhất để không mất chữ ký xanh, dấu đỏ nhạt
            List<Mat> c = new ArrayList<>();
            Core.split(img, c);
            Core.min(c.get(0), c.get(1), dark);
            Core.min(dark, c.get(2), dark);
            for (Mat m : c) m.release();
        } else img.copyTo(dark);
        Imgproc.GaussianBlur(dark, dark, new Size(0, 0), 2.0);
        double thr = 255 - (11 + Math.min(30, noise * 1.1));
        Mat ink = new Mat();
        Core.compare(dark, Scalar.all(thr), ink, Core.CMP_LT);
        dark.release();
        Mat e3 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3)), e9 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(9, 9));
        Imgproc.erode(ink, ink, e3);
        Imgproc.dilate(ink, ink, e9);
        Imgproc.GaussianBlur(ink, ink, new Size(7, 7), 0);
        // img = 255 - (255-img)*mask/255
        Mat inv = new Mat(), mk = ink;
        Core.bitwise_not(img, inv);
        if (img.channels() == 3) { mk = new Mat(); Core.merge(Arrays.asList(ink, ink, ink), mk); }
        Core.multiply(inv, mk, inv, 1 / 255.0);
        Core.bitwise_not(inv, img);
        if (mk != ink) mk.release();
        inv.release(); ink.release(); e3.release(); e9.release();
    }

    /** Nền giấy: xoá chữ ở ảnh thu nhỏ rồi làm mượt, theo từng kênh màu nên khử luôn ám vàng. */
    static Mat background(Mat src) {
        double s = 420.0 / Math.max(src.cols(), src.rows());
        Mat sm = new Mat();
        Imgproc.resize(src, sm, new Size(Math.max(8, Math.round(src.cols() * s)), Math.max(8, Math.round(src.rows() * s))), 0, 0, Imgproc.INTER_AREA);
        Imgproc.morphologyEx(sm, sm, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(15, 15)));
        Imgproc.medianBlur(sm, sm, 15);
        Imgproc.GaussianBlur(sm, sm, new Size(0, 0), 4);
        // Vùng quá tối (ảnh, mảng mực lớn) không được coi là nền giấy.
        Mat g = new Mat();
        if (sm.channels() == 3) Imgproc.cvtColor(sm, g, Imgproc.COLOR_RGB2GRAY); else sm.copyTo(g);
        double floor = Math.max(30, percentile(g, 0.5) * 0.33);
        g.release();
        Core.max(sm, Scalar.all(floor), sm);
        Mat bg = new Mat();
        Imgproc.resize(sm, bg, src.size(), 0, 0, Imgproc.INTER_CUBIC);
        sm.release();
        return bg;
    }

    /** Tăng độ tươi cho dấu đỏ, chữ ký xanh; điểm gần xám được đưa về xám để hết viền màu quanh chữ. */
    private static void boostColor(Mat rgb) {
        Mat hsv = new Mat();
        Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV);
        List<Mat> c = new ArrayList<>();
        Core.split(hsv, c);
        Mat lut = new Mat(1, 256, CvType.CV_8U);
        byte[] t = new byte[256];
        for (int i = 0; i < 256; i++) {
            double v = i < 28 ? i * 0.25 : i < 70 ? 7 + (i - 28) * (75.0 / 42) : 82 + (i - 70) * 1.12;
            t[i] = (byte) Math.min(255, Math.round(v));
        }
        lut.put(0, 0, t);
        Core.LUT(c.get(1), lut, c.get(1));
        Core.merge(c, hsv);
        Imgproc.cvtColor(hsv, rgb, Imgproc.COLOR_HSV2RGB);
        for (Mat m : c) m.release();
        hsv.release(); lut.release();
    }

    /** Đen trắng kiểu Sauvola trên ảnh đã san sáng. */
    private static Mat binarize(Mat g, double k) {
        int win = Math.max(15, Math.max(g.cols(), g.rows()) / 70) | 1;
        Mat f = new Mat(), mean = new Mat(), sq = new Mat(), sd = new Mat();
        g.convertTo(f, CvType.CV_32F);
        Imgproc.boxFilter(f, mean, CvType.CV_32F, new Size(win, win));
        Imgproc.sqrBoxFilter(f, sq, CvType.CV_32F, new Size(win, win));
        f.release();
        Mat m2 = new Mat();
        Core.multiply(mean, mean, m2);
        Core.subtract(sq, m2, sq);
        Core.max(sq, Scalar.all(0), sq);
        Core.sqrt(sq, sd);
        sq.release(); m2.release();
        double kk = 0.30 - 0.16 * k;
        // T = mean * (1 + kk*(sd/128 - 1))
        Core.multiply(sd, Scalar.all(kk / 128.0), sd);
        Core.add(sd, Scalar.all(1 - kk), sd);
        Core.multiply(mean, sd, mean);
        sd.release();
        Mat t8 = new Mat(), out = new Mat();
        mean.convertTo(t8, CvType.CV_8U);
        mean.release();
        Core.compare(g, t8, out, Core.CMP_GT);
        t8.release();
        return out;
    }

    static double percentile(Mat g, double p) {
        Mat h = new Mat();
        Imgproc.calcHist(Collections.singletonList(g), new MatOfInt(0), new Mat(), h, new MatOfInt(256), new MatOfFloat(0, 256));
        double tot = g.total() * p, a = 0;
        for (int i = 0; i < 256; i++) { a += h.get(i, 0)[0]; if (a >= tot) { h.release(); return i; } }
        h.release();
        return 255;
    }

    /** Độ nét vùng chữ, dùng để nhắc chụp lại. Càng cao càng nét; dưới BLUR_LIMIT là mờ. */
    public static final double BLUR_LIMIT = 0.52;
    public static double sharpness(Mat page) {
        Mat g = new Mat(), a = new Mat(), gx = new Mat(), gy = new Mat();
        double s = Math.min(1.0, 2200.0 / Math.max(page.cols(), page.rows()));
        Imgproc.resize(page, a, new Size(), s, s, Imgproc.INTER_AREA);
        if (a.channels() == 3) Imgproc.cvtColor(a, g, Imgproc.COLOR_RGB2GRAY); else a.copyTo(g);
        // độ dốc lớn nhất cục bộ so với biên độ sáng-tối cục bộ
        Mat k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(15, 15));
        Mat mx = new Mat(), mn = new Mat(), rg = new Mat(), k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3)), gr = new Mat();
        Imgproc.GaussianBlur(g, g, new Size(3, 3), 0);
        Imgproc.dilate(g, mx, k); Imgproc.erode(g, mn, k);
        Core.subtract(mx, mn, rg);
        Imgproc.morphologyEx(g, gr, Imgproc.MORPH_GRADIENT, k3);
        Imgproc.dilate(gr, gr, k);
        Mat mask = new Mat();
        double thr = Math.max(35, percentile(rg, 0.9) * 0.6);
        Core.compare(rg, Scalar.all(thr), mask, Core.CMP_GT);
        double r = Core.mean(rg, mask).val[0], e = Core.mean(gr, mask).val[0];
        boolean enough = Core.countNonZero(mask) > g.total() * 0.002;
        for (Mat m : new Mat[]{g, a, gx, gy, k, mx, mn, rg, k3, gr, mask}) m.release();
        return enough ? e / Math.max(1, r) : 1.0;
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
    private static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
}
