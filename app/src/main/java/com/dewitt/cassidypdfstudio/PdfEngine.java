package com.dewitt.cassidypdfstudio;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * All PDF work, framework only (PdfDocument + PdfRenderer).
 *
 * Honest limits, by design:
 * - Merge / extract copy pages by rendering them as images into a new
 *   PDF. The result looks the same, but text in it is not selectable
 *   or searchable — Android's framework has no PDF page-copy API.
 * - Images are downsampled to a sane max dimension so huge photos
 *   cannot OOM the app.
 * Every method throws Exception with a plain-language message on
 * failure; callers show it as-is.
 */
final class PdfEngine {

    interface Progress {
        void onProgress(String message);
    }

    static final int PAGE_FIT = 0;
    static final int PAGE_LETTER = 1;
    static final int PAGE_A4 = 2;

    private static final int MAX_IMAGE_DIM = 2048;
    private static final int MAX_RENDER_DIM = 3000;
    private static final float RENDER_COPY_DPI = 200f;

    private PdfEngine() {
    }

    // ---------- file naming / info helpers ----------

    static String displayName(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {
        }
        String seg = uri.getLastPathSegment();
        return seg == null ? "file" : seg;
    }

    static long fileSize(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    static String humanSize(long bytes) {
        if (bytes < 0) return "unknown size";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB",
                bytes / (1024.0 * 1024.0));
    }

    static final class PdfInfo {
        String name;
        long sizeBytes;
        int pageCount;
        final List<int[]> pageSizesPt = new ArrayList<>();
    }

    static PdfInfo readInfo(Context ctx, Uri uri) throws Exception {
        PdfInfo info = new PdfInfo();
        ContentResolver cr = ctx.getContentResolver();
        info.name = displayName(cr, uri);
        info.sizeBytes = fileSize(cr, uri);
        try (ParcelFileDescriptor fd = openPdfFd(cr, uri);
             PdfRenderer renderer = new PdfRenderer(fd)) {
            info.pageCount = renderer.getPageCount();
            int cap = Math.min(info.pageCount, 200);
            for (int i = 0; i < cap; i++) {
                try (PdfRenderer.Page page = renderer.openPage(i)) {
                    info.pageSizesPt.add(
                            new int[]{page.getWidth(), page.getHeight()});
                }
            }
        } catch (Exception e) {
            throw new Exception("That file could not be read as a PDF. "
                    + "It may be damaged or password-protected.");
        }
        return info;
    }

    static int pageCount(Context ctx, Uri uri) throws Exception {
        try (ParcelFileDescriptor fd =
                     openPdfFd(ctx.getContentResolver(), uri);
             PdfRenderer renderer = new PdfRenderer(fd)) {
            return renderer.getPageCount();
        } catch (Exception e) {
            throw new Exception("That file could not be read as a PDF. "
                    + "It may be damaged or password-protected.");
        }
    }

    private static ParcelFileDescriptor openPdfFd(ContentResolver cr,
                                                  Uri uri) throws Exception {
        ParcelFileDescriptor fd = cr.openFileDescriptor(uri, "r");
        if (fd == null) throw new Exception("Could not open that file.");
        return fd;
    }

    // ---------- images -> PDF ----------

    static void imagesToPdf(Context ctx, List<Uri> images, int pageMode,
                            File out, Progress progress) throws Exception {
        if (images.isEmpty()) throw new Exception("No images picked.");
        PdfDocument doc = new PdfDocument();
        try {
            int done = 0;
            for (Uri uri : images) {
                done++;
                if (progress != null) {
                    progress.onProgress("Adding image " + done + " of "
                            + images.size() + "…");
                }
                Bitmap bmp = decodeSampled(ctx, uri, MAX_IMAGE_DIM);
                if (bmp == null) {
                    throw new Exception("One image could not be read: "
                            + displayName(ctx.getContentResolver(), uri));
                }
                try {
                    int pageW;
                    int pageH;
                    float margin;
                    if (pageMode == PAGE_LETTER) {
                        boolean landscape = bmp.getWidth() > bmp.getHeight();
                        pageW = landscape ? 792 : 612;
                        pageH = landscape ? 612 : 792;
                        margin = 36f;
                    } else if (pageMode == PAGE_A4) {
                        boolean landscape = bmp.getWidth() > bmp.getHeight();
                        pageW = landscape ? 842 : 595;
                        pageH = landscape ? 595 : 842;
                        margin = 36f;
                    } else {
                        // Fit: page matches the image at ~144 dpi.
                        pageW = Math.max(72, bmp.getWidth() / 2);
                        pageH = Math.max(72, bmp.getHeight() / 2);
                        margin = 0f;
                    }
                    PdfDocument.Page page = doc.startPage(
                            new PdfDocument.PageInfo.Builder(
                                    pageW, pageH, done).create());
                    Canvas canvas = page.getCanvas();
                    canvas.drawColor(Color.WHITE);
                    float availW = pageW - margin * 2;
                    float availH = pageH - margin * 2;
                    float scale = Math.min(availW / bmp.getWidth(),
                            availH / bmp.getHeight());
                    float dw = bmp.getWidth() * scale;
                    float dh = bmp.getHeight() * scale;
                    float left = (pageW - dw) / 2f;
                    float top = (pageH - dh) / 2f;
                    Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    canvas.drawBitmap(bmp, null,
                            new RectF(left, top, left + dw, top + dh),
                            paint);
                    doc.finishPage(page);
                } finally {
                    bmp.recycle();
                }
            }
            writeDoc(doc, out);
        } finally {
            doc.close();
        }
    }

    /** Decode with downsampling + EXIF rotation. Null on failure. */
    static Bitmap decodeSampled(Context ctx, Uri uri, int maxDim) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / sample
                    > maxDim) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in == null) return null;
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return null;
            int rotation = exifRotation(cr, uri);
            if (rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotation);
                Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0,
                        bmp.getWidth(), bmp.getHeight(), m, true);
                if (rotated != bmp) {
                    bmp.recycle();
                    bmp = rotated;
                }
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int exifRotation(ContentResolver cr, Uri uri) {
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) return 0;
            ExifInterface exif = new ExifInterface(in);
            int orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---------- text -> PDF ----------

    static void textToPdf(String title, String body, File out,
                          Progress progress) throws Exception {
        final int pageW = 612;   // US Letter, points
        final int pageH = 792;
        final float margin = 54f;
        final float textW = pageW - margin * 2;

        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(Color.BLACK);
        titlePaint.setTextSize(20f);
        titlePaint.setTypeface(Typeface.DEFAULT_BOLD);

        Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setColor(Color.BLACK);
        bodyPaint.setTextSize(12f);

        Paint footPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        footPaint.setColor(Color.DKGRAY);
        footPaint.setTextSize(10f);

        List<String> titleLines = wrap(title == null ? "" : title.trim(),
                titlePaint, textW);
        List<String> bodyLines = wrap(body == null ? "" : body,
                bodyPaint, textW);
        if (titleLines.isEmpty() && bodyLines.isEmpty()) {
            throw new Exception("Type some text first.");
        }

        float titleLineH = 26f;
        float bodyLineH = 17f;
        float topY = margin;
        float bottomY = pageH - margin - 18f; // room for page number

        // Paginate: first page carries the title block.
        List<List<String>> pagesBody = new ArrayList<>();
        List<String> current = new ArrayList<>();
        float y = topY + titleLines.size() * titleLineH
                + (titleLines.isEmpty() ? 0 : 14f);
        for (String line : bodyLines) {
            if (y + bodyLineH > bottomY && !current.isEmpty()) {
                pagesBody.add(current);
                current = new ArrayList<>();
                y = topY;
            }
            current.add(line);
            y += bodyLineH;
        }
        pagesBody.add(current);
        int totalPages = pagesBody.size();

        PdfDocument doc = new PdfDocument();
        try {
            for (int p = 0; p < totalPages; p++) {
                if (progress != null) {
                    progress.onProgress("Writing page " + (p + 1)
                            + " of " + totalPages + "…");
                }
                PdfDocument.Page page = doc.startPage(
                        new PdfDocument.PageInfo.Builder(
                                pageW, pageH, p + 1).create());
                Canvas canvas = page.getCanvas();
                canvas.drawColor(Color.WHITE);
                float cy = topY;
                if (p == 0) {
                    for (String line : titleLines) {
                        cy += titleLineH - 6f;
                        canvas.drawText(line, margin, cy, titlePaint);
                        cy += 6f;
                    }
                    if (!titleLines.isEmpty()) cy += 14f;
                }
                for (String line : pagesBody.get(p)) {
                    cy += bodyLineH - 4f;
                    if (!line.isEmpty()) {
                        canvas.drawText(line, margin, cy, bodyPaint);
                    }
                    cy += 4f;
                }
                String footer = "Page " + (p + 1) + " of " + totalPages;
                float fw = footPaint.measureText(footer);
                canvas.drawText(footer, (pageW - fw) / 2f,
                        pageH - margin + 6f, footPaint);
                doc.finishPage(page);
            }
            writeDoc(doc, out);
        } finally {
            doc.close();
        }
    }

    /** Word-wrap preserving paragraph breaks; long words hard-split. */
    private static List<String> wrap(String text, Paint paint, float width) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        for (String paragraph : text.split("\n", -1)) {
            if (paragraph.trim().isEmpty()) {
                lines.add("");
                continue;
            }
            String rest = paragraph;
            while (!rest.isEmpty()) {
                int count = paint.breakText(rest, true, width, null);
                if (count <= 0) count = 1;
                if (count >= rest.length()) {
                    lines.add(rest.trim());
                    break;
                }
                int split = rest.lastIndexOf(' ', count);
                if (split <= 0) split = count;
                lines.add(rest.substring(0, split).trim());
                rest = rest.substring(split).trim();
            }
        }
        while (!lines.isEmpty()
                && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    // ---------- PDF -> images ----------

    /**
     * Render every page and insert into Pictures/Cassidy PDF Studio
     * via MediaStore (no permission needed for own-media inserts).
     * Returns the number of images saved.
     */
    static int pdfToImages(Context ctx, Uri uri, int dpi, boolean png,
                           Progress progress) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        String base = displayName(cr, uri);
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        base = base.replaceAll("[^A-Za-z0-9 _-]", "_");
        if (base.isEmpty()) base = "pdf";

        int saved = 0;
        try (ParcelFileDescriptor fd = openPdfFd(cr, uri);
             PdfRenderer renderer = new PdfRenderer(fd)) {
            int count = renderer.getPageCount();
            if (count == 0) throw new Exception("That PDF has no pages.");
            for (int i = 0; i < count; i++) {
                if (progress != null) {
                    progress.onProgress("Rendering page " + (i + 1)
                            + " of " + count + "…");
                }
                Bitmap bmp = renderPage(renderer, i, dpi / 72f);
                try {
                    String name = base + "-page-" + (i + 1)
                            + (png ? ".png" : ".jpg");
                    saveImageToPictures(ctx, bmp, name, png);
                    saved++;
                } finally {
                    bmp.recycle();
                }
            }
        } catch (Exception e) {
            if (saved > 0) {
                throw new Exception("Saved " + saved + " page(s), then "
                        + "hit a problem: " + e.getMessage());
            }
            throw e;
        }
        return saved;
    }

    private static void saveImageToPictures(Context ctx, Bitmap bmp,
                                            String name, boolean png)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE,
                png ? "image/png" : "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                "Pictures/Cassidy PDF Studio");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        ContentResolver cr = ctx.getContentResolver();
        Uri item = cr.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (item == null) {
            throw new Exception("Could not save into Pictures.");
        }
        try (OutputStream os = cr.openOutputStream(item)) {
            if (os == null) throw new Exception("Could not save image.");
            boolean ok = bmp.compress(
                    png ? Bitmap.CompressFormat.PNG
                            : Bitmap.CompressFormat.JPEG,
                    92, os);
            if (!ok) throw new Exception("Could not encode image.");
        }
        values.clear();
        values.put(MediaStore.Images.Media.IS_PENDING, 0);
        cr.update(item, values, null, null);
    }

    // ---------- merge / extract (render-copy) ----------

    static void mergePdfs(Context ctx, List<Uri> pdfs, File out,
                          Progress progress) throws Exception {
        if (pdfs.size() < 2) throw new Exception("Pick at least 2 PDFs.");
        PdfDocument doc = new PdfDocument();
        try {
            int pageNum = 0;
            int fileNum = 0;
            for (Uri uri : pdfs) {
                fileNum++;
                ContentResolver cr = ctx.getContentResolver();
                try (ParcelFileDescriptor fd = openPdfFd(cr, uri);
                     PdfRenderer renderer = new PdfRenderer(fd)) {
                    int count = renderer.getPageCount();
                    for (int i = 0; i < count; i++) {
                        pageNum++;
                        if (progress != null) {
                            progress.onProgress("Copying file " + fileNum
                                    + " of " + pdfs.size() + ", page "
                                    + (i + 1) + " of " + count + "…");
                        }
                        copyPage(renderer, i, doc, pageNum);
                    }
                } catch (Exception e) {
                    throw new Exception("Could not read "
                            + displayName(cr, uri)
                            + " as a PDF. It may be damaged or "
                            + "password-protected.");
                }
            }
            if (pageNum == 0) throw new Exception("No pages found.");
            writeDoc(doc, out);
        } finally {
            doc.close();
        }
    }

    /** pages are 0-based, in the order given. */
    static void extractPages(Context ctx, Uri uri, List<Integer> pages,
                             File out, Progress progress)
            throws Exception {
        if (pages.isEmpty()) throw new Exception("No pages chosen.");
        PdfDocument doc = new PdfDocument();
        try {
            ContentResolver cr = ctx.getContentResolver();
            try (ParcelFileDescriptor fd = openPdfFd(cr, uri);
                 PdfRenderer renderer = new PdfRenderer(fd)) {
                int count = renderer.getPageCount();
                int pageNum = 0;
                for (int p : pages) {
                    if (p < 0 || p >= count) {
                        throw new Exception("Page " + (p + 1)
                                + " does not exist — this PDF has "
                                + count + " page(s).");
                    }
                    pageNum++;
                    if (progress != null) {
                        progress.onProgress("Copying page " + (p + 1)
                                + " (" + pageNum + " of "
                                + pages.size() + ")…");
                    }
                    copyPage(renderer, p, doc, pageNum);
                }
            }
            writeDoc(doc, out);
        } finally {
            doc.close();
        }
    }

    /** Render one source page into a new PDF page of the same size. */
    private static void copyPage(PdfRenderer renderer, int index,
                                 PdfDocument doc, int pageNum)
            throws Exception {
        int pageW;
        int pageH;
        Bitmap bmp;
        try (PdfRenderer.Page page = renderer.openPage(index)) {
            pageW = Math.max(1, page.getWidth());
            pageH = Math.max(1, page.getHeight());
        }
        bmp = renderPage(renderer, index, RENDER_COPY_DPI / 72f);
        try {
            PdfDocument.Page outPage = doc.startPage(
                    new PdfDocument.PageInfo.Builder(
                            pageW, pageH, pageNum).create());
            Canvas canvas = outPage.getCanvas();
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(bmp, null,
                    new RectF(0, 0, pageW, pageH), paint);
            doc.finishPage(outPage);
        } finally {
            bmp.recycle();
        }
    }

    /** Render a page to a bitmap, dimension-capped, OOM-retried once. */
    private static Bitmap renderPage(PdfRenderer renderer, int index,
                                     float scale) throws Exception {
        try (PdfRenderer.Page page = renderer.openPage(index)) {
            float s = scale;
            int maxSide = Math.max(page.getWidth(), page.getHeight());
            if (maxSide * s > MAX_RENDER_DIM) {
                s = (float) MAX_RENDER_DIM / maxSide;
            }
            return renderAt(page, s);
        } catch (OutOfMemoryError oom) {
            try (PdfRenderer.Page page = renderer.openPage(index)) {
                return renderAt(page, 1.0f);
            } catch (OutOfMemoryError oom2) {
                throw new Exception("That page is too large to render "
                        + "on this phone. Try a lower quality.");
            }
        }
    }

    private static Bitmap renderAt(PdfRenderer.Page page, float scale) {
        int w = Math.max(1, Math.round(page.getWidth() * scale));
        int h = Math.max(1, Math.round(page.getHeight() * scale));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        page.render(bmp, null, null,
                PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
        return bmp;
    }

    // ---------- output ----------

    private static void writeDoc(PdfDocument doc, File out)
            throws Exception {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(out)) {
            doc.writeTo(fos);
        } catch (Exception e) {
            throw new Exception("Could not write the PDF file.");
        }
    }

    static void copyToUri(Context ctx, File src, Uri dest)
            throws Exception {
        try (InputStream in = new java.io.FileInputStream(src);
             OutputStream os =
                     ctx.getContentResolver().openOutputStream(dest, "wt")) {
            if (os == null) throw new Exception("Could not open the "
                    + "destination file.");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        } catch (Exception e) {
            throw new Exception("Saving failed: " + e.getMessage());
        }
    }
}
