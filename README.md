# PDF360 — Android PDF Viewer, Editor & Smart Chapter Splitter (Phase 1)

Built for massive textbooks (**4 GB – 10 GB+, 10,000+ pages**), completely offline, with **Deep AMOLED** and **Warm Paper** themes.

## In-Place Updates Built In
This project includes a permanent signing key (`app/pdf360-signing.jks`) wired into Gradle so every future APK built on GitHub installs **directly on top of your existing PDF360 app** without losing your bookshelf, reading progress, or cached chapter maps.
- Keep your GitHub repository **Private** (since your personal update key is inside `app/pdf360-signing.jks`).
- Never delete `app/pdf360-signing.jks` or change `applicationId = "com.pdf360.app"`.
- For each future update, we simply bump `versionCode` (`1 -> 2 -> 3...`).

## How to Build the APK on GitHub (No Android Studio Needed)
1. Create a new **Private** repository on GitHub named `PDF360`.
2. Unzip `PDF360_GitHub_Ready.zip` and upload all files inside the `PDF360` folder (including `.github` and `app/pdf360-signing.jks`).
3. Open the **Actions** tab → **Build PDF360 APK** → **Run workflow**.
4. Wait ~2–3 minutes, open the finished run, and download **`PDF360-Debug-APK`** to install on your phone.
