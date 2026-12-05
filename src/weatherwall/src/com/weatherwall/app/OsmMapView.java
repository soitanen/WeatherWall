package com.weatherwall.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Простая слайп-карта на тайлах OpenStreetMap без внешних библиотек.
 * Маркер всегда в центре: тащим карту или щиплем — меняются координаты центра.
 */
public class OsmMapView extends View {

    private static final int TILE = 256;
    private static final float MIN_ZOOM = 2f;
    private static final float MAX_ZOOM = 19f;

    // 7 дней — минимальный срок кэша по правилам OSM; не бомбим сервер лишними потоками
    private static final long CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final String[] TILE_HOSTS = {
            "https://tile.openstreetmap.org/%d/%d/%d.png",       // основной
            "https://a.tile.openstreetmap.fr/hot/%d/%d/%d.png",  // резерв (HOT)
            "https://a.basemaps.cartocdn.com/dark_all/%d/%d/%d.png" // тёмный стиль
    };

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(160);
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2);

    private final Paint tilePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint placeholderPaint = new Paint();
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Set<String> pending = Collections.synchronizedSet(new HashSet<String>());

    private final ScaleGestureDetector scaleDetector;
    private float zoom = 12f;
    private double centerX, centerY; // в пикселях мира при текущем zoom
    private float lastX, lastY;
    private int activePointerId = -1;
    private String userAgent;
    private File tileDir;

    public OsmMapView(Context context) {
        super(context);
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        init();
    }

    public OsmMapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        init();
    }

    private void init() {
        tileDir = new File(getContext().getCacheDir(), "osm-tiles");
        if (!tileDir.exists()) {
            tileDir.mkdirs();
        }
        placeholderPaint.setColor(0xFF14161C);
        markerPaint.setColor(0xFFFF5252);
        markerPaint.setStrokeWidth(3f);
        markerPaint.setStyle(Paint.Style.STROKE);
        setCenter(55.7558, 37.6173); // Москва по умолчанию
    }

    public void setUserAgent(String ua) {
        userAgent = ua;
    }

    /** Перейти к сохранённому месту (или к разумному умолчанию). */
    public void setCenter(double lat, double lon) {
        double world = worldSize();
        centerX = lonToX(lon, world);
        centerY = latToY(lat, world);
        clampCenter(world);
        invalidate();
        notifyCenter();
    }

    public double getCenterLat() {
        return yToLat(centerY, worldSize());
    }

    public double getCenterLon() {
        return xToLon(centerX, worldSize());
    }

    public float getZoom() {
        return zoom;
    }

    /** Интерфейс для обновления подписи координат в активности. */
    public interface OnCenterChangeListener {
        void onCenterChanged(double lat, double lon, float zoom);
    }

    private OnCenterChangeListener listener;

    public void setOnCenterChangeListener(OnCenterChangeListener l) {
        listener = l;
    }

    private void notifyCenter() {
        if (listener != null) {
            listener.onCenterChanged(getCenterLat(), getCenterLon(), zoom);
        }
    }

    private double worldSize() {
        return TILE * Math.pow(2.0, zoom);
    }

    private void clampCenter(double world) {
        centerX = ((centerX % world) + world) % world;
        centerY = Math.max(0, Math.min(world, centerY));
    }

    private static double lonToX(double lon, double world) {
        return (lon + 180.0) / 360.0 * world;
    }

    private static double xToLon(double x, double world) {
        return x / world * 360.0 - 180.0;
    }

    private static double latToY(double lat, double world) {
        double r = Math.toRadians(lat);
        return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * world;
    }

    private static double yToLat(double y, double world) {
        double n = Math.PI - 2.0 * Math.PI * y / world;
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        int z = (int) Math.floor(zoom);
        double scale = Math.pow(2.0, zoom - z);
        float tilePx = (float) (TILE * scale); // без округления — иначе между плитками щели
        double left = centerX - w / 2.0;
        double top = centerY - h / 2.0;
        int count = 1 << z;

        int minTx = (int) Math.floor(left / tilePx) - 1;
        int maxTx = (int) Math.floor((left + w) / tilePx) + 1;
        int minTy = (int) Math.floor(top / tilePx) - 1;
        int maxTy = (int) Math.floor((top + h) / tilePx) + 1;

        for (int tx = minTx; tx <= maxTx; tx++) {
            int x = ((tx % count) + count) % count;
            for (int ty = minTy; ty <= maxTy; ty++) {
                if (ty < 0 || ty >= count) {
                    continue;
                }
                float dx = (float) (tx * tilePx - left);
                float dy = (float) (ty * tilePx - top);
                RectF dst = new RectF(dx, dy, dx + tilePx, dy + tilePx);
                Bitmap bmp = CACHE.get(key(z, x, ty));

                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, dst, tilePaint);
                    continue;
                }

                // Пока тайл нужного зума грузится, рисуем его часть из кэша меньшего зума —
                // так при щипке не появляются чёрные квадраты.
                if (!drawParentTile(canvas, z, x, ty, dst)) {
                    canvas.drawRect(dst, placeholderPaint);
                }
                requestTile(z, x, ty);
            }
        }

        // маркер «дом» в центре экрана
        float cx = w / 2f, cy = h / 2f;
        canvas.drawCircle(cx, cy, 16f, markerPaint);
        canvas.drawLine(cx - 28f, cy, cx - 8f, cy, markerPaint);
        canvas.drawLine(cx + 8f, cy, cx + 28f, cy, markerPaint);
        canvas.drawLine(cx, cy - 28f, cx, cy - 8f, markerPaint);
        canvas.drawLine(cx, cy + 8f, cx, cy + 28f, markerPaint);
    }

    /** Берём кэшированный «родительский» тайл и рисуем из него нужную четверть. */
    private boolean drawParentTile(Canvas canvas, int z, int x, int y, RectF dst) {
        for (int pz = z - 1; pz >= (int) MIN_ZOOM; pz--) {
            int shift = z - pz;
            int div = 1 << shift;
            int px = x >> shift, py = y >> shift;
            Bitmap parent = CACHE.get(key(pz, px, py));
            if (parent == null) {
                continue;
            }
            int sub = TILE / div;
            if (sub <= 0) {
                continue;
            }
            int sx = (x & (div - 1)) * sub;
            int sy = (y & (div - 1)) * sub;
            canvas.drawBitmap(parent,
                    new Rect(sx, sy, sx + sub, sy + sub), dst, tilePaint);
            return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = event.getPointerId(0);
                lastX = event.getX(0);
                lastY = event.getY(0);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                activePointerId = event.getPointerId(index);
                lastX = event.getX(index);
                lastY = event.getY(index);
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int other = index == 0 ? 1 : 0;
                if (other < event.getPointerCount()) {
                    activePointerId = event.getPointerId(other);
                    lastX = event.getX(other);
                    lastY = event.getY(other);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                    int idx = event.findPointerIndex(activePointerId);
                    if (idx < 0) {
                        break;
                    }
                    float x = event.getX(idx), y = event.getY(idx);
                    double world = worldSize();
                    centerX -= (x - lastX);
                    centerY -= (y - lastY);
                    clampCenter(world);
                    lastX = x;
                    lastY = y;
                    invalidate();
                    notifyCenter();
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activePointerId = -1;
                break;
            default:
                break;
        }
        return true;
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            double oldWorld = worldSize();
            zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * detector.getScaleFactor()));
            double newWorld = worldSize();
            double k = newWorld / oldWorld;
            centerX *= k;
            centerY *= k;
            clampCenter(newWorld);
            invalidate();
            notifyCenter();
            return true;
        }
    }

    private static String key(int z, int x, int y) {
        return z + "/" + x + "/" + y;
    }

    private void requestTile(final int z, final int x, final int y) {
        final String key = key(z, x, y);
        if (pending.contains(key)) {
            return;
        }
        pending.add(key);
        final String ua = userAgent == null ? "WeatherWall/1.8" : userAgent;
        LOADER.execute(() -> {
            try {
                Bitmap bmp = loadFromDisk(z, x, y);
                if (bmp == null) {
                    byte[] data = null;
                    for (String host : TILE_HOSTS) {
                        try {
                            data = HttpUtil.getBytes(
                                    String.format(java.util.Locale.US, host, z, x, y), ua);
                            break;
                        } catch (Exception ignored) {
                            // следующий источник
                        }
                    }
                    if (data != null) {
                        bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (bmp != null) {
                            saveToDisk(z, x, y, data);
                        }
                    }
                }
                if (bmp != null) {
                    CACHE.put(key, bmp);
                }
            } catch (Exception ignored) {
            } finally {
                pending.remove(key);
                postInvalidate();
            }
        });
    }

    private Bitmap loadFromDisk(int z, int x, int y) {
        File f = tileFile(z, x, y);
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < CACHE_TTL_MS) {
            byte[] data = readFile(f);
            if (data != null) {
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        }
        return null;
    }

    private void saveToDisk(int z, int x, int y, byte[] data) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tileFile(z, x, y));
            out.write(data);
        } catch (Exception ignored) {
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static byte[] readFile(File f) {
        try {
            byte[] data = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = 0;
            while (n < data.length) {
                int r = in.read(data, n, data.length - n);
                if (r <= 0) {
                    break;
                }
                n += r;
            }
            in.close();
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private File tileFile(int z, int x, int y) {
        return new File(tileDir, z + "_" + x + "_" + y + ".png");
    }
}
