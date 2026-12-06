# PDF360 — Android PDF Viewer, Editor & Smart Chapter Splitter (Phase 1)

Built for massive textbooks and reference books (**4 GB – 10 GB+, 10,000+ pages**), completely offline and subscription-free.

## What's Inside Phase 1
- **Dual Built-In Themes:** Switch anytime between **Deep AMOLED** (night study) and **Warm Paper** (daytime reading), or follow your phone's automatic Day/Night schedule.
- **Direct-From-Storage 10,000-Page Reader:** Opens huge PDFs directly via Android's 64-bit file descriptor without copying the book into RAM. Includes:
  - **1-Tap Margin Crop** (trims blank white borders for larger text)
  - **Smart Dark Mode** (darkens white paper while preserving natural hues in photos, charts, and diagrams)
  - **Jump-Back Pill** (`← Back to p.X`) whenever you jump to another page or chapter
  - **10,000-Page Quick Scrubber & Go-To-Page**
  - **Editor Toolbar:** Highlights, Freehand Ink drawing, Sticky Notes, and Page Rotate / Delete
- **Smart Chapter Splitter:**
  - Searchable multi-level chapter tree with **Parts / Chapters / Subtopics** depth toggle
  - **1-Tap Start & End Page Peek** before splitting
  - Live filename preview using your exact format: `Chapter Name - Book Name - Page Range.pdf`
  - Short Book Name editor, Printed vs. PDF page offset toggle, and optional order prefix
  - **Quick Extract**, **Merge into Study Pack**, and **Full-Book Background Split** with live progress notifications

## How to Open & Run in Android Studio
1. Unzip `PDF360_Phase1_Android.zip`.
2. Open Android Studio (Ladybug / Koala or newer) → **Open** → select the `PDF360` folder.
3. Let Gradle sync download dependencies (requires internet once for initial sync).
4. Connect your Android phone (Android 8.0 / API 26+) or start an emulator and press **Run**.

## Architecture Note for 4 GB – 10 GB Files
- **Viewing:** Uses Android's native 64-bit `PdfRenderer` directly on `ParcelFileDescriptor` with a tiny 5-page bitmap cache, so 10,000-page / 10 GB books scroll smoothly with minimal RAM.
- **Splitting & Editing:** Uses disk-backed temp-file streaming (`MemoryUsageSetting.setupTempFileOnly()`) behind a clean `PdfCoreEngine` interface. For ultra-fast sub-5-second full-book splits on 4–10 GB files, a native C++ QPDF/MuPDF module can be plugged straight into `PdfCoreEngine` in Phase 2 without changing any UI code.
