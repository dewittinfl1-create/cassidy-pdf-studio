# Cassidy PDF Studio

**Create and convert PDFs on your phone — documents never leave the
device.** Seven tools in one small app, no internet permission, no account.

Built by [DeWitt Digital & Creative Services](https://github.com/dewittinfl1-create).

## Tools

1. **Images → PDF** — pick up to 100 photos, reorder them, choose page
   size (fit image / US Letter / A4), save or share the PDF.
2. **Text → PDF** — type or paste text with an optional title; word wrap,
   multi-page, "Page X of Y" footer.
3. **PDF → Images** — render pages at 96/150/300 dpi as PNG or JPG into
   `Pictures/Cassidy PDF Studio`.
4. **Merge PDFs** — combine two or more PDFs in the order you choose.
5. **Extract pages** — pull pages out with a spec like `2-5` or `1,3,7-9`.
6. **PDF info** — page count, file size, per-page sizes.
7. **Recent files** — the last 30 documents you made.

## Honest limitations

- Merge and extract copy pages as rendered pictures (200 dpi). They look
  identical, but text in the result isn't selectable or searchable —
  Android's framework has no page-copy API, and the app says so up front.
- Password-protected or damaged PDFs get a plain refusal.
- No text extraction, editing, OCR, or signing in v1.0.

## Privacy

- **No permissions at all** — file access goes through Android's photo
  picker and Storage Access Framework, so you choose exactly what it sees.
- No internet. Your documents never leave the phone.
- No account, no ads, no tracking, no analytics.

## Requirements

- Android 12 (API 31) or newer.

## Building

Framework-only Java — no Gradle, no AndroidX, no third-party dependencies.
`manual-build/build.sh` builds and signs with your own keystore supplied
through environment variables (`ANDROID_SDK`, `KS_FILE`, `KS_PASS`,
`KS_ALIAS`).

## License

Apache License 2.0 — see [LICENSE](LICENSE).
