# PureShrink for iOS (SwiftUI + AVFoundation + PDFKit)

نسخة iOS الأصلية (Native Swift / SwiftUI) المتوافقة مع نفس سيرفر الضغط الهجين (`backend/server.py`).

## المميزات
1. **على الجهاز (بدون إنترنت):**
   - **الفيديو:** ضغط HEVC عبر `VideoToolbox` / `AVFoundation` مع حفظ مسار الصوت كما هو، أو إعادة تغليف سريعة (`AVAssetExportPresetPassthrough`).
   - **الـ PDF:** ضغط Lossless عبر `CoreGraphics` مع إبقاء النصوص Vector 100%، وضغط ذكي لصفحات الصور/السكان بدون فقدان ملحوظ.
2. **عبر السيرفر (الوضع الهجين):**
   - يتصل بنفس سيرفر الكمبيوتر (`http://<IP>:8787`) للاستفادة من `libx265` و `PyMuPDF`.

## لماذا لا يمكن بناء ملف `.ipa` مباشرة على Windows؟
نظام iOS يشترط وجود **macOS + Xcode** لتصريف وتوقيع ملف `.ipa`.

## طرق تشغيل وبناء النسخة على الآيفون:
### الطريقة 1: على جهاز Mac
1. ثبّت XcodeGen (أو افتح مشروع SwiftUI في Xcode وأضف مجلد `PureShrink/`):
   ```bash
   brew install xcodegen
   cd ios_app
   xcodegen generate
   open PureShrink.xcodeproj
   ```
2. اختر حساب Apple Developer الخاص بك في `Signing & Capabilities` ثم اضغط **Run** لتثبيته مباشرة على الآيفون، أو **Product -> Archive** لتصدير `.ipa`.

### الطريقة 2: عبر GitHub Actions مجاناً (بدون Mac)
تم تجهيز ملف `.github/workflows/ios-build.yml` (انقله إلى جذر المستودع `.github/workflows/` عند الرفع إلى GitHub) ليقوم ببناء `PureShrink-unsigned.ipa` تلقائياً على خادم `macos-latest`، وبعدها يمكنك تثبيته على الآيفون عبر **AltStore** أو **Sideloadly** أو توقيعه بشهادة مطور.
