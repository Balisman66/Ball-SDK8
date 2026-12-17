# بناء APK محليًا — Santa claus

مجلد Android الأصلي موجود داخل `android/` ومولّد من إعدادات Expo الحالية. المشروع مضبوط على **Android API 37** و**Build Tools 37.0.0** لأن وحدات Expo في SDK 58 تتطلب التجميع باستخدام API 37 أو أحدث؛ لا تخفّض `compileSdkVersion` إلى 36.

## المتطلبات

- Node.js وpnpm لتثبيت اعتمادات JavaScript.
- JDK 17 أو أحدث.
- Android SDK Platform 37 وBuild Tools 37.0.0 وNDK `27.1.12297006`، مع قبول رخص Android SDK.
- اتصال بالإنترنت في أول بناء، لأن Gradle Wrapper ينزّل إصدار Gradle المحدد في `android/gradle/wrapper/gradle-wrapper.properties` والاعتمادات المطلوبة.

## بناء APK للتثبيت

من جذر المشروع:

```bash
pnpm install --frozen-lockfile
cd android
./gradlew assembleDebug
```

على Windows استخدم `gradlew.bat assembleDebug`. بعد نجاح البناء ستجد APK التجريبي الموقّع بمفتاح debug هنا:

```text
android/app/build/outputs/apk/debug/app-debug.apk
```

انسخ APK إلى الهاتف وثبّته. قد تحتاج إلى السماح بتثبيت التطبيقات من هذا المصدر. هذا APK للاختبار المباشر، وليس حزمة نشر متجر Google Play. يضم البناء معماريتي `armeabi-v7a` و`arm64-v8a`.

إذا عدّلت إعدادات Expo أو الإضافات الأصلية، أعد توليد مشروع Android أولًا من جذر المشروع:

```bash
pnpm exec expo prebuild --platform android --no-install
```

ثم أعد أمر Gradle أعلاه. لا تعد تشغيل prebuild بعد إجراء تعديلات يدوية مباشرة داخل `android/` إلا إذا كنت تريد إعادة توليد الملفات الأصلية.

## حالة التحقق

اجتازت تعديلات المصدر `pnpm check` و`pnpm test` (25 اختبارًا ناجحًا واختبار واحد متجاوز) و`pnpm lint`. جرى اختبار كود `AimVision.kt` على 171 إطارًا من فيديو اللعب: كُشف محور العصا في 132 إطارًا ووُلّد مسار إلى كرة في 56 إطارًا، مقارنةً بـ6 إطارات في النسخة السابقة. كما نجح الاختبار الخوارزمي على صور اصطناعية بخمس زوايا ومواقع مختلفة. هذه اختبارات مصدر وصور، وليست اختبار APK أو التقاط شاشة حي.

**لم يُنشأ APK ولم تُختبر `MediaProjection` أو طبقة Android على هاتف فعلي.** بعد تثبيت APK، امنح إذن الظهور فوق التطبيقات ووافق على مشاركة الشاشة من نافذة Android لكل جلسة. إذا لم تظهر النقط أو لم تصطف، أرسل تسجيل شاشة قصيرًا مع وصف طراز الهاتف وإصدار Android.
