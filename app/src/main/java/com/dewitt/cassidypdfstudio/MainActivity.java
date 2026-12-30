package com.dewitt.cassidypdfstudio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cassidy PDF Studio — create and convert PDFs on the phone.
 * Framework only, no permissions, no internet. Crash-proofing per
 * fleet lessons: guarded init/render, fail-safe prefs, all heavy
 * work off the UI thread with progress, plain error messages.
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK_IMAGES = 100;
    private static final int REQ_PICK_PDF = 101;
    private static final int REQ_PICK_PDFS = 102;
    private static final int REQ_CREATE_DOC = 103;

    private enum PdfPurpose { TO_IMAGES, EXTRACT, INFO }

    private Store store;
    private ExecutorService worker;
    private boolean busy;

    private AlertDialog progressDialog;
    private TextView progressText;

    // Tool state
    private final List<Uri> pickedImages = new ArrayList<>();
    private int imagePageMode = PdfEngine.PAGE_FIT;
    private final List<Uri> mergeList = new ArrayList<>();
    private final Map<String, Integer> mergeCounts = new HashMap<>();
    private Uri currentPdf;
    private PdfEngine.PdfInfo currentInfo;
    private PdfPurpose pdfPurpose;
    private int toImagesDpi = 150;
    private boolean toImagesPng = true;

    // Pending SAF save of a generated temp file
    private File pendingTemp;
    private String pendingRecentLabel;

    private String screen = "home";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            store = new Store(this);
            worker = Executors.newSingleThreadExecutor();
        } catch (Throwable ignored) {
        }
        safeShowHome();
    }

    @Override
    protected void onDestroy() {
        try {
            if (worker != null) worker.shutdownNow();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (busy) return;
        if (!"home".equals(screen)) {
            safeShowHome();
        } else {
            super.onBackPressed();
        }
    }

    // ---------- screen scaffolding ----------

    private LinearLayout screenRoot(String titleText, String subtitle) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        if (!"home".equals(screen)) {
            Button back = Ui.secondary(this, "← Back");
            back.setOnClickListener(v -> {
                if (!busy) safeShowHome();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            back.setLayoutParams(blp);
            root.addView(back);
        }
        TextView title = Ui.title(this, titleText);
        title.setPadding(0, Ui.dp(this, 10), 0, 0);
        root.addView(title);
        if (subtitle != null) {
            TextView sub = Ui.body(this, subtitle);
            sub.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
            root.addView(sub);
        }
        setContentView(scroll);
        try {
            Ui.applyInsets(this);
        } catch (Throwable ignored) {
        }
        return root;
    }

    private void safeShowHome() {
        try {
            showHome();
        } catch (Throwable t) {
            showFallback();
        }
    }

    private void showFallback() {
        try {
            screen = "home";
            LinearLayout root = screenRoot("Cassidy PDF Studio",
                    "Something hiccuped. Tap Retry.");
            Button retry = Ui.primary(this, "Retry");
            retry.setLayoutParams(Ui.matchWrap(this, 16));
            retry.setOnClickListener(v -> safeShowHome());
            root.addView(retry);
        } catch (Throwable ignored) {
        }
    }

    private void showHome() {
        screen = "home";
        LinearLayout root = screenRoot("Cassidy PDF Studio",
                "Make and convert PDFs right on your phone. "
                        + "No internet, no account, nothing leaves "
                        + "the device.");

        addTool(root, "Images → PDF",
                "Turn photos into one PDF, in the order you choose.",
                v -> showImagesTool());
        addTool(root, "Text → PDF",
                "Type or paste text and get a clean, paged PDF.",
                v -> showTextTool());
        addTool(root, "PDF → Images",
                "Save every page of a PDF as a picture.",
                v -> pickPdf(PdfPurpose.TO_IMAGES));
        addTool(root, "Merge PDFs",
                "Combine two or more PDFs into one file.",
                v -> showMergeTool());
        addTool(root, "Extract pages",
                "Pull chosen pages out of a PDF into a new PDF.",
                v -> pickPdf(PdfPurpose.EXTRACT));
        addTool(root, "PDF info",
                "Page count, page sizes and file size.",
                v -> pickPdf(PdfPurpose.INFO));
        addTool(root, "Recent files",
                "What you made lately in this app.",
                v -> showRecent());

        TextView footer = Ui.centered(this,
                "Cassidy PDF Studio v1.0 · DeWitt Digital & Creative "
                        + "Services\nNo ads. No tracking. No internet.",
                Ui.MUTED, 13);
        footer.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8));
        root.addView(footer);
    }

    private void addTool(LinearLayout root, String label, String detail,
                         View.OnClickListener click) {
        LinearLayout row = Ui.row(this, label, detail);
        row.setOnClickListener(click);
        root.addView(row);
    }

    // ---------- Images -> PDF ----------

    private void showImagesTool() {
        try {
            screen = "images";
            LinearLayout root = screenRoot("Images → PDF",
                    "Pick photos, put them in order, choose a page "
                            + "size, then create the PDF.");

            Button pick = Ui.primary(this, pickedImages.isEmpty()
                    ? "Pick images" : "Pick more images");
            pick.setLayoutParams(Ui.matchWrap(this, 12));
            pick.setOnClickListener(v -> pickImages());
            root.addView(pick);

            if (!pickedImages.isEmpty()) {
                TextView count = Ui.body(this,
                        pickedImages.size() + " image(s) chosen, "
                                + "in this order:");
                count.setPadding(0, Ui.dp(this, 14), 0, 0);
                root.addView(count);
                for (int i = 0; i < pickedImages.size(); i++) {
                    root.addView(imageRow(i));
                }
                if (pickedImages.size() > 1) {
                    Button clear = Ui.secondary(this, "Clear all");
                    clear.setLayoutParams(Ui.matchWrap(this, 12));
                    clear.setOnClickListener(v -> {
                        pickedImages.clear();
                        showImagesTool();
                    });
                    root.addView(clear);
                }

                root.addView(Ui.heading(this, "Page size"));
                RadioGroup group = new RadioGroup(this);
                group.addView(radio("Fit each image (no white borders)",
                        PdfEngine.PAGE_FIT));
                group.addView(radio("US Letter (8.5 × 11 in)",
                        PdfEngine.PAGE_LETTER));
                group.addView(radio("A4", PdfEngine.PAGE_A4));
                group.check(imagePageMode);
                group.setOnCheckedChangeListener(
                        (g, id) -> imagePageMode = id);
                root.addView(group);

                Button create = Ui.primary(this, "Create PDF");
                create.setLayoutParams(Ui.matchWrap(this, 18));
                create.setOnClickListener(v -> createImagesPdf());
                root.addView(create);
            }
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    private RadioButton radio(String label, int id) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(label);
        rb.setTextColor(Ui.TEXT);
        rb.setTextSize(16);
        rb.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        return rb;
    }

    private View imageRow(final int index) {
        Uri uri = pickedImages.get(index);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_panel);
        int pad = Ui.dp(this, 10);
        row.setPadding(pad, pad, pad, pad);
        row.setLayoutParams(Ui.matchWrap(this, 8));

        ImageView thumb = new ImageView(this);
        int size = Ui.dp(this, 56);
        thumb.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setTag(uri.toString());
        row.addView(thumb);
        loadThumb(thumb, uri);

        TextView label = Ui.body(this, (index + 1) + ". "
                + PdfEngine.displayName(getContentResolver(), uri));
        label.setTextColor(Ui.TEXT);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        llp.leftMargin = Ui.dp(this, 12);
        label.setLayoutParams(llp);
        row.addView(label);

        row.addView(smallButton("↑", v -> {
            if (index > 0) {
                Uri u = pickedImages.remove(index);
                pickedImages.add(index - 1, u);
                showImagesTool();
            }
        }));
        row.addView(smallButton("↓", v -> {
            if (index < pickedImages.size() - 1) {
                Uri u = pickedImages.remove(index);
                pickedImages.add(index + 1, u);
                showImagesTool();
            }
        }));
        row.addView(smallButton("✕", v -> {
            pickedImages.remove(index);
            showImagesTool();
        }));
        return row;
    }

    private Button smallButton(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setTextColor(Ui.TEXT);
        b.setBackgroundResource(R.drawable.bg_button_secondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 52), Ui.dp(this, 52));
        lp.leftMargin = Ui.dp(this, 6);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    private void loadThumb(final ImageView view, final Uri uri) {
        if (worker == null) return;
        try {
            worker.execute(() -> {
                Bitmap bmp = PdfEngine.decodeSampled(
                        getApplicationContext(), uri, 160);
                if (bmp == null) return;
                runOnUiThread(() -> {
                    try {
                        if (uri.toString().equals(view.getTag())) {
                            view.setImageBitmap(bmp);
                        }
                    } catch (Throwable ignored) {
                    }
                });
            });
        } catch (Throwable ignored) {
        }
    }

    private void pickImages() {
        try {
            Intent intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.setType("image/*");
            intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 100);
            startActivityForResult(intent, REQ_PICK_IMAGES);
        } catch (Throwable t) {
            // Fallback: generic document picker, images only.
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.setType("image/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(intent, REQ_PICK_IMAGES);
            } catch (Throwable t2) {
                Ui.toast(this, "No image picker found on this phone.");
            }
        }
    }

    private void createImagesPdf() {
        final List<Uri> images = new ArrayList<>(pickedImages);
        final int mode = imagePageMode;
        runJob("Creating PDF…", progress -> {
            File temp = tempFile("images.pdf");
            PdfEngine.imagesToPdf(getApplicationContext(), images, mode,
                    temp, progress);
            return temp;
        }, temp -> startSave(temp, "images.pdf",
                "Images → PDF (" + images.size() + " image(s))"));
    }

    // ---------- Text -> PDF ----------

    private void showTextTool() {
        try {
            screen = "text";
            LinearLayout root = screenRoot("Text → PDF",
                    "Give it a title (optional), type or paste your "
                            + "text, and create a clean PDF with page "
                            + "numbers.");

            EditText title = editField("Title (optional)", false);
            title.setLayoutParams(Ui.matchWrap(this, 12));
            root.addView(title);

            EditText body = editField("Your text…", true);
            body.setMinLines(10);
            body.setGravity(Gravity.TOP);
            body.setLayoutParams(Ui.matchWrap(this, 12));
            root.addView(body);

            Button create = Ui.primary(this, "Create PDF");
            create.setLayoutParams(Ui.matchWrap(this, 18));
            create.setOnClickListener(v -> {
                String t = title.getText().toString();
                String b = body.getText().toString();
                if (t.trim().isEmpty() && b.trim().isEmpty()) {
                    Ui.toast(this, "Type some text first.");
                    return;
                }
                String suggested = t.trim().isEmpty()
                        ? "document.pdf"
                        : sanitizeFileName(t.trim()) + ".pdf";
                runJob("Creating PDF…", progress -> {
                    File temp = tempFile(suggested);
                    PdfEngine.textToPdf(t, b, temp, progress);
                    return temp;
                }, temp -> startSave(temp, suggested,
                        "Text → PDF" + (t.trim().isEmpty()
                                ? "" : ": " + t.trim())));
            });
            root.addView(create);
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    private EditText editField(String hint, boolean multiline) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(Ui.MUTED);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(16);
        et.setBackgroundResource(R.drawable.bg_panel);
        int pad = Ui.dp(this, 14);
        et.setPadding(pad, pad, pad, pad);
        if (multiline) {
            et.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            et.setSingleLine(true);
        }
        return et;
    }

    private String sanitizeFileName(String name) {
        String clean = name.replaceAll("[^A-Za-z0-9 _-]", "").trim();
        if (clean.length() > 60) clean = clean.substring(0, 60).trim();
        return clean.isEmpty() ? "document" : clean;
    }

    // ---------- pick a PDF (to-images / extract / info) ----------

    private void pickPdf(PdfPurpose purpose) {
        pdfPurpose = purpose;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("application/pdf");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, REQ_PICK_PDF);
        } catch (Throwable t) {
            Ui.toast(this, "No file picker found on this phone.");
        }
    }

    private void onPdfPicked(Uri uri) {
        currentPdf = uri;
        currentInfo = null;
        runJob("Reading PDF…", progress -> {
            currentInfo = PdfEngine.readInfo(
                    getApplicationContext(), uri);
            return null;
        }, ignored -> {
            if (pdfPurpose == PdfPurpose.TO_IMAGES) showToImagesTool();
            else if (pdfPurpose == PdfPurpose.EXTRACT) showExtractTool();
            else showInfoTool();
        });
    }

    private String infoSummary() {
        if (currentInfo == null) return "";
        return currentInfo.name + "\n"
                + currentInfo.pageCount + " page(s) · "
                + PdfEngine.humanSize(currentInfo.sizeBytes);
    }

    // ---------- PDF -> Images ----------

    private void showToImagesTool() {
        try {
            screen = "toimages";
            LinearLayout root = screenRoot("PDF → Images",
                    "Every page becomes a picture, saved into "
                            + "Pictures/Cassidy PDF Studio.");
            TextView info = Ui.body(this, infoSummary());
            info.setTextColor(Ui.TEXT);
            info.setPadding(0, Ui.dp(this, 10), 0, 0);
            root.addView(info);

            root.addView(Ui.heading(this, "Quality"));
            RadioGroup quality = new RadioGroup(this);
            quality.addView(radio("Standard (150 dpi) — good for "
                    + "sharing", 150));
            quality.addView(radio("High (300 dpi) — sharp, bigger "
                    + "files", 300));
            quality.addView(radio("Screen (96 dpi) — smallest files",
                    96));
            quality.check(toImagesDpi);
            quality.setOnCheckedChangeListener(
                    (g, id) -> toImagesDpi = id);
            root.addView(quality);

            root.addView(Ui.heading(this, "Picture type"));
            RadioGroup format = new RadioGroup(this);
            format.addView(radio("PNG — crisp text", 1));
            format.addView(radio("JPG — smaller files", 0));
            format.check(toImagesPng ? 1 : 0);
            format.setOnCheckedChangeListener(
                    (g, id) -> toImagesPng = (id == 1));
            root.addView(format);

            Button save = Ui.primary(this, "Save page images");
            save.setLayoutParams(Ui.matchWrap(this, 18));
            save.setOnClickListener(v -> {
                final Uri uri = currentPdf;
                final int dpi = toImagesDpi;
                final boolean png = toImagesPng;
                final String label = "PDF → Images: "
                        + (currentInfo == null ? "PDF"
                                : currentInfo.name);
                runJob("Rendering pages…", progress -> {
                    int n = PdfEngine.pdfToImages(
                            getApplicationContext(), uri, dpi, png,
                            progress);
                    return n;
                }, n -> {
                    addRecent(label, n + " image(s) saved to "
                            + "Pictures/Cassidy PDF Studio");
                    showDone("Saved " + n + " image(s) into "
                            + "Pictures/Cassidy PDF Studio. "
                            + "Find them in your Gallery / Photos app.");
                });
            });
            root.addView(save);
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    // ---------- Merge ----------

    private void showMergeTool() {
        try {
            screen = "merge";
            LinearLayout root = screenRoot("Merge PDFs",
                    "Pick two or more PDFs, put them in order, and "
                            + "combine them into one file.\n\n"
                            + "Honest note: pages are copied as "
                            + "pictures of each page, so the merged "
                            + "PDF looks the same but its text is not "
                            + "selectable or searchable.");

            Button pick = Ui.primary(this, mergeList.isEmpty()
                    ? "Pick PDFs" : "Pick more PDFs");
            pick.setLayoutParams(Ui.matchWrap(this, 12));
            pick.setOnClickListener(v -> pickPdfs());
            root.addView(pick);

            for (int i = 0; i < mergeList.size(); i++) {
                root.addView(mergeRow(i));
            }

            if (mergeList.size() >= 2) {
                Button merge = Ui.primary(this, "Merge into one PDF");
                merge.setLayoutParams(Ui.matchWrap(this, 18));
                merge.setOnClickListener(v -> {
                    final List<Uri> pdfs = new ArrayList<>(mergeList);
                    runJob("Merging…", progress -> {
                        File temp = tempFile("merged.pdf");
                        PdfEngine.mergePdfs(getApplicationContext(),
                                pdfs, temp, progress);
                        return temp;
                    }, temp -> startSave(temp, "merged.pdf",
                            "Merged " + pdfs.size() + " PDFs"));
                });
                root.addView(merge);
            } else if (mergeList.size() == 1) {
                TextView hint = Ui.body(this,
                        "Pick at least one more PDF to merge.");
                hint.setPadding(0, Ui.dp(this, 14), 0, 0);
                root.addView(hint);
            }
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    private View mergeRow(final int index) {
        Uri uri = mergeList.get(index);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_panel);
        int pad = Ui.dp(this, 12);
        row.setPadding(pad, pad, pad, pad);
        row.setLayoutParams(Ui.matchWrap(this, 8));

        Integer count = mergeCounts.get(uri.toString());
        String detail = count == null ? "counting pages…"
                : count + " page(s)";
        TextView label = Ui.body(this, (index + 1) + ". "
                + PdfEngine.displayName(getContentResolver(), uri)
                + "\n" + detail);
        label.setTextColor(Ui.TEXT);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        label.setLayoutParams(llp);
        row.addView(label);

        row.addView(smallButton("↑", v -> {
            if (index > 0) {
                Uri u = mergeList.remove(index);
                mergeList.add(index - 1, u);
                showMergeTool();
            }
        }));
        row.addView(smallButton("↓", v -> {
            if (index < mergeList.size() - 1) {
                Uri u = mergeList.remove(index);
                mergeList.add(index + 1, u);
                showMergeTool();
            }
        }));
        row.addView(smallButton("✕", v -> {
            mergeList.remove(index);
            showMergeTool();
        }));
        return row;
    }

    private void pickPdfs() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("application/pdf");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, REQ_PICK_PDFS);
        } catch (Throwable t) {
            Ui.toast(this, "No file picker found on this phone.");
        }
    }

    private void loadMergeCounts() {
        if (worker == null) return;
        final List<Uri> snapshot = new ArrayList<>(mergeList);
        try {
            worker.execute(() -> {
                boolean changed = false;
                for (Uri uri : snapshot) {
                    if (!mergeCounts.containsKey(uri.toString())) {
                        try {
                            int n = PdfEngine.pageCount(
                                    getApplicationContext(), uri);
                            mergeCounts.put(uri.toString(), n);
                            changed = true;
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (changed) {
                    runOnUiThread(() -> {
                        if ("merge".equals(screen) && !busy) {
                            showMergeTool();
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---------- Extract pages ----------

    private void showExtractTool() {
        try {
            screen = "extract";
            LinearLayout root = screenRoot("Extract pages",
                    "Pull chosen pages into a new PDF.\n\n"
                            + "Honest note: pages are copied as "
                            + "pictures of each page, so the new PDF "
                            + "looks the same but its text is not "
                            + "selectable or searchable.");
            TextView info = Ui.body(this, infoSummary());
            info.setTextColor(Ui.TEXT);
            info.setPadding(0, Ui.dp(this, 10), 0, 0);
            root.addView(info);

            EditText range = editField(
                    "Pages, like 2-5 or 1,3,7-9", false);
            range.setInputType(InputType.TYPE_CLASS_TEXT);
            range.setLayoutParams(Ui.matchWrap(this, 14));
            root.addView(range);

            Button extract = Ui.primary(this, "Extract pages");
            extract.setLayoutParams(Ui.matchWrap(this, 18));
            extract.setOnClickListener(v -> {
                List<Integer> pages;
                try {
                    pages = parsePageRange(range.getText().toString(),
                            currentInfo == null ? 0
                                    : currentInfo.pageCount);
                } catch (Exception e) {
                    Ui.toast(this, e.getMessage());
                    return;
                }
                final Uri uri = currentPdf;
                final String label = "Extracted " + pages.size()
                        + " page(s) from "
                        + (currentInfo == null ? "PDF"
                                : currentInfo.name);
                runJob("Extracting…", progress -> {
                    File temp = tempFile("extracted-pages.pdf");
                    PdfEngine.extractPages(getApplicationContext(), uri,
                            pages, temp, progress);
                    return temp;
                }, temp -> startSave(temp, "extracted-pages.pdf",
                        label));
            });
            root.addView(extract);
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    /** "2-5", "3", "1,3,7-9" -> 0-based page list, order preserved. */
    static List<Integer> parsePageRange(String input, int pageCount)
            throws Exception {
        List<Integer> pages = new ArrayList<>();
        if (input == null || input.trim().isEmpty()) {
            throw new Exception("Type which pages, like 2-5.");
        }
        for (String part : input.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            try {
                if (p.contains("-")) {
                    String[] bits = p.split("-", 2);
                    int from = Integer.parseInt(bits[0].trim());
                    int to = Integer.parseInt(bits[1].trim());
                    if (from > to) {
                        int tmp = from;
                        from = to;
                        to = tmp;
                    }
                    for (int i = from; i <= to; i++) pages.add(i - 1);
                } else {
                    pages.add(Integer.parseInt(p) - 1);
                }
            } catch (NumberFormatException e) {
                throw new Exception("Could not read \"" + p
                        + "\". Use pages like 2-5 or 1,3,7.");
            }
            if (pages.size() > 1000) {
                throw new Exception("That is too many pages at once.");
            }
        }
        if (pages.isEmpty()) {
            throw new Exception("Type which pages, like 2-5.");
        }
        for (int p : pages) {
            if (p < 0 || (pageCount > 0 && p >= pageCount)) {
                throw new Exception("Page " + (p + 1)
                        + " does not exist — this PDF has "
                        + pageCount + " page(s).");
            }
        }
        return pages;
    }

    // ---------- PDF info ----------

    private void showInfoTool() {
        try {
            screen = "info";
            LinearLayout root = screenRoot("PDF info", null);
            if (currentInfo == null) {
                root.addView(Ui.body(this, "No PDF read yet."));
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(currentInfo.name).append("\n\n");
            sb.append("Pages: ").append(currentInfo.pageCount)
                    .append("\n");
            sb.append("File size: ")
                    .append(PdfEngine.humanSize(currentInfo.sizeBytes))
                    .append("\n\nPage sizes:\n");
            int shown = Math.min(currentInfo.pageSizesPt.size(), 50);
            for (int i = 0; i < shown; i++) {
                int[] s = currentInfo.pageSizesPt.get(i);
                sb.append("Page ").append(i + 1).append(": ")
                        .append(String.format(Locale.US,
                                "%.2f × %.2f in (%d × %d pt)",
                                s[0] / 72.0, s[1] / 72.0, s[0], s[1]))
                        .append("\n");
            }
            if (currentInfo.pageCount > shown) {
                sb.append("…and ")
                        .append(currentInfo.pageCount - shown)
                        .append(" more page(s).\n");
            }
            TextView info = Ui.body(this, sb.toString().trim());
            info.setTextColor(Ui.TEXT);
            info.setPadding(0, Ui.dp(this, 10), 0, 0);
            root.addView(info);

            Button another = Ui.secondary(this, "Check another PDF");
            another.setLayoutParams(Ui.matchWrap(this, 18));
            another.setOnClickListener(
                    v -> pickPdf(PdfPurpose.INFO));
            root.addView(another);
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    // ---------- Recent ----------

    private void showRecent() {
        try {
            screen = "recent";
            LinearLayout root = screenRoot("Recent files",
                    "Things you made lately in Cassidy PDF Studio.");
            List<String[]> items = readRecent();
            if (items.isEmpty()) {
                TextView empty = Ui.body(this,
                        "Nothing yet. Make your first PDF from the "
                                + "home screen.");
                empty.setPadding(0, Ui.dp(this, 14), 0, 0);
                root.addView(empty);
                return;
            }
            SimpleDateFormat fmt = new SimpleDateFormat(
                    "MMM d, h:mm a", Locale.US);
            for (String[] item : items) {
                String when;
                try {
                    when = fmt.format(new Date(Long.parseLong(item[0])));
                } catch (Throwable t) {
                    when = "";
                }
                LinearLayout row = Ui.row(this, item[1],
                        (when.isEmpty() ? "" : when + " · ") + item[2]);
                row.setClickable(false);
                root.addView(row);
            }
            Button clear = Ui.secondary(this, "Clear recent list");
            clear.setLayoutParams(Ui.matchWrap(this, 16));
            clear.setOnClickListener(v -> {
                if (store != null) store.putString("recent", "");
                showRecent();
            });
            root.addView(clear);
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong opening that tool.");
            safeShowHome();
        }
    }

    private List<String[]> readRecent() {
        List<String[]> out = new ArrayList<>();
        try {
            String raw = store == null ? ""
                    : store.getString("recent", "");
            if (raw == null || raw.isEmpty()) return out;
            for (String line : raw.split("\n")) {
                String[] parts = line.split("\\|", 3);
                if (parts.length == 3) out.add(parts);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void addRecent(String label, String detail) {
        try {
            if (store == null) return;
            String cleanLabel = label.replace('|', ' ')
                    .replace('\n', ' ');
            String cleanDetail = detail.replace('|', ' ')
                    .replace('\n', ' ');
            String entry = System.currentTimeMillis() + "|"
                    + cleanLabel + "|" + cleanDetail;
            String raw = store.getString("recent", "");
            List<String> lines = new ArrayList<>();
            lines.add(entry);
            if (raw != null && !raw.isEmpty()) {
                for (String line : raw.split("\n")) {
                    if (!line.isEmpty() && lines.size() < 30) {
                        lines.add(line);
                    }
                }
            }
            store.putString("recent", String.join("\n", lines));
        } catch (Throwable ignored) {
        }
    }

    // ---------- done / share ----------

    private void showDone(String message) {
        try {
            new AlertDialog.Builder(this)
                    .setTitle("Done")
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show();
        } catch (Throwable ignored) {
            Ui.toast(this, message);
        }
    }

    private void offerShare(final File file, final String savedName) {
        try {
            new AlertDialog.Builder(this)
                    .setTitle("Saved")
                    .setMessage("Saved as " + savedName
                            + ".\n\nWant to share it too?")
                    .setPositiveButton("Share", (d, w) -> shareFile(file))
                    .setNegativeButton("Not now", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void shareFile(File file) {
        try {
            Uri uri = ShareProvider.uriFor(file);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("application/pdf");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "Share PDF"));
        } catch (Throwable t) {
            Ui.toast(this, "No app found to share with.");
        }
    }

    // ---------- SAF save ----------

    private File tempFile(String name) throws Exception {
        File dir = new File(getCacheDir(), "shared");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("Could not prepare a work folder.");
        }
        return new File(dir, name);
    }

    private void startSave(File temp, String suggestedName,
                           String recentLabel) {
        pendingTemp = temp;
        pendingRecentLabel = recentLabel;
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.setType("application/pdf");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_TITLE, suggestedName);
            startActivityForResult(intent, REQ_CREATE_DOC);
        } catch (Throwable t) {
            Ui.toast(this, "No file saver found on this phone. "
                    + "Use Share instead.");
            offerShare(temp, suggestedName);
        }
    }

    // ---------- background job runner ----------

    private interface Job<T> {
        T run(PdfEngine.Progress progress) throws Exception;
    }

    private interface JobDone<T> {
        void onDone(T result);
    }

    private <T> void runJob(String startMessage, Job<T> job,
                            JobDone<T> done) {
        if (busy) return;
        if (worker == null) {
            Ui.toast(this, "The app is still starting. Try again.");
            return;
        }
        busy = true;
        showProgress(startMessage);
        try {
            worker.execute(() -> {
                T result = null;
                String error = null;
                try {
                    result = job.run(message -> runOnUiThread(
                            () -> updateProgress(message)));
                } catch (Throwable t) {
                    error = t.getMessage() == null
                            ? "Something went wrong. Please try again."
                            : t.getMessage();
                }
                final T finalResult = result;
                final String finalError = error;
                runOnUiThread(() -> {
                    busy = false;
                    hideProgress();
                    if (isFinishing() || isDestroyed()) return;
                    if (finalError != null) {
                        showDone(finalError);
                    } else {
                        try {
                            done.onDone(finalResult);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            });
        } catch (Throwable t) {
            busy = false;
            hideProgress();
            Ui.toast(this, "Something went wrong. Please try again.");
        }
    }

    private void showProgress(String message) {
        try {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            int pad = Ui.dp(this, 24);
            box.setPadding(pad, pad, pad, pad);
            box.addView(new ProgressBar(this));
            progressText = Ui.body(this, message);
            progressText.setTextColor(Ui.TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = Ui.dp(this, 16);
            progressText.setLayoutParams(lp);
            box.addView(progressText);
            progressDialog = new AlertDialog.Builder(this)
                    .setView(box)
                    .setCancelable(false)
                    .create();
            progressDialog.show();
        } catch (Throwable ignored) {
        }
    }

    private void updateProgress(String message) {
        try {
            if (progressText != null) progressText.setText(message);
        } catch (Throwable ignored) {
        }
    }

    private void hideProgress() {
        try {
            if (progressDialog != null) progressDialog.dismiss();
        } catch (Throwable ignored) {
        }
        progressDialog = null;
        progressText = null;
    }

    // ---------- activity results ----------

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        try {
            if (resultCode != RESULT_OK || data == null) {
                if (requestCode == REQ_CREATE_DOC) {
                    pendingTemp = null;
                    Ui.toast(this, "Save cancelled — the PDF was "
                            + "not saved.");
                }
                return;
            }
            switch (requestCode) {
                case REQ_PICK_IMAGES: {
                    List<Uri> uris = extractUris(data);
                    if (!uris.isEmpty()) {
                        pickedImages.addAll(uris);
                    }
                    showImagesTool();
                    break;
                }
                case REQ_PICK_PDF: {
                    Uri uri = data.getData();
                    if (uri != null) onPdfPicked(uri);
                    break;
                }
                case REQ_PICK_PDFS: {
                    List<Uri> uris = extractUris(data);
                    if (!uris.isEmpty()) {
                        mergeList.addAll(uris);
                        loadMergeCounts();
                    }
                    showMergeTool();
                    break;
                }
                case REQ_CREATE_DOC: {
                    Uri dest = data.getData();
                    final File temp = pendingTemp;
                    final String label = pendingRecentLabel;
                    pendingTemp = null;
                    pendingRecentLabel = null;
                    if (dest == null || temp == null) return;
                    final String savedName = PdfEngine.displayName(
                            getContentResolver(), dest);
                    runJob("Saving…", progress -> {
                        PdfEngine.copyToUri(getApplicationContext(),
                                temp, dest);
                        return null;
                    }, ignored -> {
                        addRecent(label == null ? "PDF" : label,
                                "Saved as " + savedName);
                        offerShare(temp, savedName);
                    });
                    break;
                }
                default:
                    break;
            }
        } catch (Throwable t) {
            Ui.toast(this, "Something went wrong with that pick.");
        }
    }

    private List<Uri> extractUris(Intent data) {
        List<Uri> uris = new ArrayList<>();
        try {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount();
                     i++) {
                    Uri u = data.getClipData().getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
        } catch (Throwable ignored) {
        }
        return uris;
    }
}
