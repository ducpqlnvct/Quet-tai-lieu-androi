package vn.quettailieu.core;

import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import java.util.*;

/** Tìm 4 góc tờ giấy: sinh nhiều ứng viên, chấm điểm theo độ bám mép, rồi tinh chỉnh từng cạnh. */
public final class DocDetector {
    private DocDetector() {}

    public static final class Result {
        /** Thứ tự: trên-trái, trên-phải, dưới-phải, dưới-trái; toạ độ điểm ảnh của ảnh vào. */
        public final Point[] corners;
        public final double score;
        Result(Point[] c, double s) { corners = c; score = s; }
    }

    /** @param rgb ảnh 8UC3 (RGB). @param refine true cho ảnh chụp, false cho xem trước. Trả null nếu không thấy giấy. */
    public static Result detect(Mat rgb, boolean refine) {
        double scale = 512.0 / Math.max(rgb.cols(), rgb.rows());
        Mat small = new Mat();
        Imgproc.resize(rgb, small, new Size(Math.round(rgb.cols() * scale), Math.round(rgb.rows() * scale)), 0, 0, Imgproc.INTER_AREA);
        Mat lab = new Mat();
        Imgproc.cvtColor(small, lab, Imgproc.COLOR_RGB2Lab);
        List<Mat> ch = new ArrayList<>();
        Core.split(lab, ch);
        // Xoá chữ trên giấy để nội dung không gây nhiễu mép.
        Mat k7 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(9, 9));
        List<Mat> planes = new ArrayList<>();
        for (Mat c : ch) {
            Mat m = new Mat();
            Imgproc.morphologyEx(c, m, Imgproc.MORPH_CLOSE, k7);
            Imgproc.GaussianBlur(m, m, new Size(5, 5), 0);
            planes.add(m);
        }
        Mat grad = gradient(planes);
        List<Point[]> cands = new ArrayList<>();
        double minArea = small.total() * 0.10;
        Mat k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
        // 1) mép theo Canny, nhiều ngưỡng
        for (int[] t : new int[][]{{12, 36}, {25, 75}, {50, 150}}) {
            Mat all = Mat.zeros(small.size(), CvType.CV_8U);
            for (Mat p : planes) {
                Mat e = new Mat();
                Imgproc.Canny(p, e, t[0], t[1]);
                Core.bitwise_or(all, e, all);
                e.release();
            }
            Imgproc.dilate(all, all, k3);
            collect(all, cands, minArea);
            all.release();
        }
        // 2) vùng sáng / vùng khác màu theo Otsu, thêm ngưỡng lệch
        for (int i = 0; i < 3; i++) {
            Mat b = new Mat();
            double o = Imgproc.threshold(planes.get(i), b, 0, 255, Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
            double[] offs = i == 0 ? new double[]{0, 15, 30, -15} : new double[]{0};
            for (double d : offs) {
                Imgproc.threshold(planes.get(i), b, o + d, 255, Imgproc.THRESH_BINARY);
                Mat op = new Mat();
                Imgproc.morphologyEx(b, op, Imgproc.MORPH_OPEN, k7);
                collect(op, cands, minArea);
                if (i > 0) { Core.bitwise_not(op, op); collect(op, cands, minArea); }
                op.release();
            }
            b.release();
        }
        Point[] best = null;
        double bestScore = 0;
        for (Point[] q : cands) {
            double s = score(q, grad, planes.get(0), small.total());
            if (s > bestScore) { bestScore = s; best = q; }
        }
        Result r = null;
        if (best != null && bestScore > 0.30) {
            Point[] full = new Point[4];
            for (int i = 0; i < 4; i++) full[i] = new Point(best[i].x / scale, best[i].y / scale);
            if (refine) full = refine(rgb, full);
            r = new Result(clamp(full, rgb.cols(), rgb.rows()), bestScore);
        }
        for (Mat m : ch) m.release();
        for (Mat m : planes) m.release();
        small.release(); lab.release(); grad.release();
        return r;
    }

    private static Mat gradient(List<Mat> planes) {
        Mat out = null;
        for (Mat p : planes) {
            Mat gx = new Mat(), gy = new Mat(), m = new Mat();
            Imgproc.Sobel(p, gx, CvType.CV_32F, 1, 0);
            Imgproc.Sobel(p, gy, CvType.CV_32F, 0, 1);
            Core.magnitude(gx, gy, m);
            if (out == null) out = m; else { Core.max(out, m, out); m.release(); }
            gx.release(); gy.release();
        }
        Imgproc.dilate(out, out, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(5, 5)));
        return out;
    }

    private static void collect(Mat bin, List<Point[]> out, double minArea) {
        List<MatOfPoint> cs = new ArrayList<>();
        Mat h = new Mat();
        Mat pad = new Mat();
        Core.copyMakeBorder(bin, pad, 1, 1, 1, 1, Core.BORDER_CONSTANT, new Scalar(0));
        Imgproc.findContours(pad, cs, h, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE, new Point(-1, -1));
        for (MatOfPoint c : cs) {
            Rect br = Imgproc.boundingRect(c);
            if (br.area() < minArea) { c.release(); continue; }
            MatOfInt hi = new MatOfInt();
            Imgproc.convexHull(c, hi);
            Point[] cp = c.toArray();
            int[] idx = hi.toArray();
            List<Point> hull = new ArrayList<>();
            for (int i : idx) hull.add(cp[i]);
            MatOfPoint2f h2 = new MatOfPoint2f(hull.toArray(new Point[0])), ap = new MatOfPoint2f();
            Imgproc.approxPolyDP(h2, ap, 0.006 * Imgproc.arcLength(h2, true), true);
            Point[] q = reduceToQuad(new ArrayList<>(Arrays.asList(ap.toArray())));
            if (q != null && area(q) >= minArea) out.add(order(q));
            h2.release(); ap.release(); hi.release(); c.release();
        }
        h.release(); pad.release();
    }

    /** Bỏ dần cạnh ngắn nhất về diện tích, kéo dài hai cạnh kề: chịu được góc bị che/gập. */
    private static Point[] reduceToQuad(List<Point> p) {
        while (p.size() > 4) {
            int n = p.size(), bi = -1;
            double ba = Double.MAX_VALUE;
            Point bp = null;
            for (int i = 0; i < n; i++) {
                Point a = p.get((i + n - 1) % n), b = p.get(i), c = p.get((i + 1) % n), d = p.get((i + 2) % n);
                Point x = intersect(a, b, d, c);
                if (x == null) continue;
                // giao điểm phải nằm phía ngoài cạnh b-c
                if ((x.x - b.x) * (b.x - a.x) + (x.y - b.y) * (b.y - a.y) < 0) continue;
                if ((x.x - c.x) * (c.x - d.x) + (x.y - c.y) * (c.y - d.y) < 0) continue;
                double t = Math.abs((c.x - b.x) * (x.y - b.y) - (c.y - b.y) * (x.x - b.x)) / 2;
                if (t < ba) { ba = t; bi = i; bp = x; }
            }
            if (bi < 0) return null;
            int j = (bi + 1) % n;
            p.set(bi, bp);
            p.remove(j);
        }
        return p.size() == 4 ? p.toArray(new Point[0]) : null;
    }

    private static double score(Point[] q, Mat grad, Mat light, double total) {
        for (int i = 0; i < 4; i++) {
            double ang = angle(q[(i + 3) % 4], q[i], q[(i + 1) % 4]);
            if (ang < 50 || ang > 130) return 0;
            if (q[i].x < -0.1 * grad.cols() || q[i].x > 1.1 * grad.cols() || q[i].y < -0.1 * grad.rows() || q[i].y > 1.1 * grad.rows()) return 0;
        }
        if (!Imgproc.isContourConvex(new MatOfPoint(q))) return 0;
        double a = dist(q[0], q[1]), b = dist(q[1], q[2]), c = dist(q[2], q[3]), d = dist(q[3], q[0]);
        if (Math.min(a, c) / Math.max(a, c) < 0.45 || Math.min(b, d) / Math.max(b, d) < 0.45) return 0;
        double[] sup = new double[4];
        double cx = (q[0].x + q[1].x + q[2].x + q[3].x) / 4, cy = (q[0].y + q[1].y + q[2].y + q[3].y) / 4;
        double in = 0, out = 0; int cnt = 0;
        for (int s = 0; s < 4; s++) {
            Point p = q[s], r = q[(s + 1) % 4];
            double nx = -(r.y - p.y), ny = r.x - p.x, nl = Math.hypot(nx, ny) + 1e-6;
            nx /= nl; ny /= nl;
            double mx = (p.x + r.x) / 2, my = (p.y + r.y) / 2;
            if ((cx - mx) * nx + (cy - my) * ny < 0) { nx = -nx; ny = -ny; }
            int ok = 0, N = 40, border = 0;
            for (int i = 1; i < N; i++) {
                double t = i / (double) N, x = p.x + t * (r.x - p.x), y = p.y + t * (r.y - p.y);
                if (x < 3 || y < 3 || x > grad.cols() - 4 || y > grad.rows() - 4) { border++; continue; }
                if (grad.get((int) y, (int) x)[0] > 28) ok++;
                double i1 = at(light, x + nx * 7, y + ny * 7), o1 = at(light, x - nx * 7, y - ny * 7);
                if (i1 >= 0 && o1 >= 0) { in += i1; out += o1; cnt++; }
            }
            // cạnh trùng khung hình: chấp nhận nhưng điểm thấp
            sup[s] = (ok + 0.55 * border) / (N - 1);
        }
        double min = Math.min(Math.min(sup[0], sup[1]), Math.min(sup[2], sup[3]));
        double avg = (sup[0] + sup[1] + sup[2] + sup[3]) / 4;
        double ar = Math.min(1, area(q) / total);
        double bright = cnt == 0 ? 0 : Math.max(-1, Math.min(1, (in - out) / cnt / 25.0));
        double base = 0.55 * avg + 0.45 * min;
        return base * base * (0.55 + 0.45 * Math.sqrt(ar)) * (0.85 + 0.15 * bright);
    }

    /** Với từng cạnh, dò điểm đổi sáng mạnh nhất theo pháp tuyến ở độ phân giải cao rồi khớp đường thẳng. */
    private static Point[] refine(Mat rgb, Point[] q) {
        double sc = Math.min(1.0, 1800.0 / Math.max(rgb.cols(), rgb.rows()));
        Mat m = new Mat(), g = new Mat();
        Imgproc.resize(rgb, m, new Size(), sc, sc, Imgproc.INTER_AREA);
        Imgproc.cvtColor(m, g, Imgproc.COLOR_RGB2GRAY);
        Imgproc.GaussianBlur(g, g, new Size(5, 5), 0);
        double[][] lines = new double[4][];
        double cx = 0, cy = 0;
        for (Point p : q) { cx += p.x * sc / 4; cy += p.y * sc / 4; }
        for (int s = 0; s < 4; s++) {
            Point a = new Point(q[s].x * sc, q[s].y * sc), b = new Point(q[(s + 1) % 4].x * sc, q[(s + 1) % 4].y * sc);
            double len = dist(a, b), dx = (b.x - a.x) / len, dy = (b.y - a.y) / len, nx = -dy, ny = dx;
            if ((cx - a.x) * nx + (cy - a.y) * ny < 0) { nx = -nx; ny = -ny; }
            List<Point> pts = new ArrayList<>();
            int R = 14;
            for (int i = 0; i <= 90; i++) {
                double t = 0.05 + 0.90 * i / 90.0, x = a.x + dx * len * t, y = a.y + dy * len * t;
                double bv = 7, bo = 0; boolean f = false;
                for (int o = -R; o <= R; o++) {
                    double v1 = at(g, x + nx * (o + 2), y + ny * (o + 2)), v0 = at(g, x + nx * (o - 2), y + ny * (o - 2));
                    if (v1 < 0 || v0 < 0) continue;
                    double v = Math.abs(v1 - v0) * (1 - 0.35 * Math.abs(o) / R);
                    if (v > bv) { bv = v; bo = o; f = true; }
                }
                if (f) pts.add(new Point(x + nx * bo, y + ny * bo));
            }
            lines[s] = new double[]{dx, dy, a.x, a.y};
            if (pts.size() >= 25) {
                double[] L = ransac(pts);
                if (L != null && Math.abs(L[0] * dx + L[1] * dy) > 0.995) lines[s] = L;
            }
        }
        m.release(); g.release();
        Point[] out = new Point[4];
        for (int i = 0; i < 4; i++) {
            double[] l1 = lines[(i + 3) % 4], l2 = lines[i];
            Point x = intersect(new Point(l1[2], l1[3]), new Point(l1[2] + l1[0] * 100, l1[3] + l1[1] * 100),
                    new Point(l2[2], l2[3]), new Point(l2[2] + l2[0] * 100, l2[3] + l2[1] * 100));
            if (x == null || dist(x, new Point(q[i].x * sc, q[i].y * sc)) > 45) out[i] = q[i];
            else out[i] = new Point(x.x / sc, x.y / sc);
        }
        return out;
    }

    private static double[] ransac(List<Point> pts) {
        Random r = new Random(7);
        List<Point> best = new ArrayList<>();
        for (int it = 0; it < 120; it++) {
            Point a = pts.get(r.nextInt(pts.size())), b = pts.get(r.nextInt(pts.size()));
            double l = dist(a, b);
            if (l < 40) continue;
            List<Point> in = new ArrayList<>();
            for (Point p : pts) if (Math.abs((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) / l < 2.0) in.add(p);
            if (in.size() > best.size()) best = in;
        }
        if (best.size() < 20) return null;
        Mat L = new Mat();
        MatOfPoint2f mp = new MatOfPoint2f(best.toArray(new Point[0]));
        Imgproc.fitLine(mp, L, Imgproc.DIST_L2, 0, 0.01, 0.01);
        double[] o = {L.get(0, 0)[0], L.get(1, 0)[0], L.get(2, 0)[0], L.get(3, 0)[0]};
        L.release(); mp.release();
        return o;
    }

    private static double at(Mat g, double x, double y) {
        int ix = (int) Math.round(x), iy = (int) Math.round(y);
        if (ix < 0 || iy < 0 || ix >= g.cols() || iy >= g.rows()) return -1;
        return g.get(iy, ix)[0];
    }

    static Point[] clamp(Point[] q, int w, int h) {
        Point[] o = new Point[4];
        for (int i = 0; i < 4; i++) o[i] = new Point(Math.max(0, Math.min(w - 1, q[i].x)), Math.max(0, Math.min(h - 1, q[i].y)));
        return o;
    }

    public static Point[] order(Point[] p) {
        final double cx = (p[0].x + p[1].x + p[2].x + p[3].x) / 4, cy = (p[0].y + p[1].y + p[2].y + p[3].y) / 4;
        Point[] s = p.clone();
        Arrays.sort(s, (a, b) -> Double.compare(Math.atan2(a.y - cy, a.x - cx), Math.atan2(b.y - cy, b.x - cx)));
        int st = 0;
        for (int i = 1; i < 4; i++) if (s[i].x + s[i].y < s[st].x + s[st].y) st = i;
        return new Point[]{s[st], s[(st + 1) % 4], s[(st + 2) % 4], s[(st + 3) % 4]};
    }

    static Point intersect(Point a, Point b, Point c, Point d) {
        double x1 = b.x - a.x, y1 = b.y - a.y, x2 = d.x - c.x, y2 = d.y - c.y, den = x1 * y2 - y1 * x2;
        if (Math.abs(den) < 1e-6) return null;
        double t = ((c.x - a.x) * y2 - (c.y - a.y) * x2) / den;
        return new Point(a.x + t * x1, a.y + t * y1);
    }

    static double dist(Point a, Point b) { return Math.hypot(a.x - b.x, a.y - b.y); }

    static double area(Point[] q) {
        double s = 0;
        for (int i = 0; i < q.length; i++) { Point a = q[i], b = q[(i + 1) % q.length]; s += a.x * b.y - b.x * a.y; }
        return Math.abs(s) / 2;
    }

    static double angle(Point a, Point b, Point c) {
        double d = ((a.x - b.x) * (c.x - b.x) + (a.y - b.y) * (c.y - b.y)) / (dist(a, b) * dist(c, b) + 1e-9);
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, d))));
    }
}
