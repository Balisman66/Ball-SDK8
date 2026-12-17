# ملاحظات بحث التنفيذ

## صفحة اللعبة الرسمية على Google Play

في صفحة Google Play المفتوحة بتاريخ 29 نوفمبر 2026، اسم اللعبة Pool Live Tour Max، ومعرّفها `com.PoolLiveTour`، والناشر RETA GAMES. وصفها الرسمي يصفها بأنها لعبة بلياردو تنافسية متعددة اللاعبين، ويذكر إتقان التصويب والتحكم بالكرة البيضاء والتخطيط للزوايا. لا يصف المتجر أداة تصويب عائمة؛ شكل المؤشر والخط المرجعي يعتمد على فيديو المستخدم، لا على تخمين من الوصف. الصفحة تعرض تحديثًا بتاريخ 28 أكتوبر 2026.

المصدر: [صفحة Pool Live Tour Max على Google Play](https://play.google.com/store/apps/details?id=com.PoolLiveTour)

## ملف الفيديو الذي أرسله المستخدم

- 1560×720، H.264، 2342 إطارًا، مدة 53.43 ثانية.
- التوقيت الفعلي للإطارات متغيّر؛ متوسط الإطارات من الطوابع الزمنية نحو 43.9 إطار/ثانية، والوسيط نحو 45 إطار/ثانية، وفواصل الإطارات الشائعة 21–24 مللي ثانية.
- في مقطع 18–23 ثانية تظهر الكرة الهدف البنفسجية وخط التصويب، ويتغير اتجاه الخط مع بقاء علامة الهدف حول الكرة؛ هذا يطابق طلب تثبيت الدائرة على الكرة المستهدفة وتدوير الخط حولها.
- المقاطع المرجعية الكثيفة موجودة ضمن `reference_frames/` في مجلد المشروع. إطار 20.5 ثانية قيس تقريبًا البيضاء (726،489) والكرة البنفسجية (780،315)، وهي إحداثيات الفيديو قبل التحجيم وليست معايرة نهائية.

## متطلبات Android الموثقة

- MediaProjection يتيح التقاط شاشة الجهاز أو نافذة تطبيق إلى Surface بإطارات حيّة. تتطلب كل جلسة موافقة المستخدم؛ وعلى Android 14+ يستخدم رمز MediaProjection مرة واحدة لإنشاء VirtualDisplay. تستلزم خدمة foreground تصريح نوع `mediaProjection` وإذني `FOREGROUND_SERVICE` و`FOREGROUND_SERVICE_MEDIA_PROJECTION`. يجب طلب موافقة الالتقاط أولًا ثم بدء الخدمة والحصول على MediaProjection.
- `SYSTEM_ALERT_WINDOW` يتيح `TYPE_APPLICATION_OVERLAY` فوق التطبيقات الأخرى. عندما يستهدف التطبيق API 23+ يمنح المستخدم هذا الإذن يدويًا من شاشة إدارة صلاحيات النوافذ، ويمكن فحصه عبر `Settings.canDrawOverlays()`.
- بناءً على ذلك، Expo Go ليس سطح اختبار للميزة الأصلية: يلزم APK/Development Build مخصص مع موافقة المستخدم على أذونات النظام واختبار فعلي على Android. ينبغي أن تظهر إشعارات foreground أثناء الالتقاط، وأن يتوقف الالتقاط عند الإنهاء أو إلغاء الجلسة.

المراجع الرسمية:
- [Media projection](https://developer.android.com/media/grow/media-projection)
- [SYSTEM_ALERT_WINDOW](https://developer.android.com/reference/android/Manifest.permission#SYSTEM_ALERT_WINDOW)
- [Media projection foreground service type](https://developer.android.com/develop/background-work/services/fgs/service-types#media-projection)

## المسار الأصلي في Expo

Expo Modules API مصمم لإضافة قدرات Kotlin وSwift أصلية وربطها بـJavaScript عبر الوحدة النمطية. دليل Expo يوضح وحدة محلية Android/Kotlin مع ملف JavaScript/TypeScript للواجهة. يكشف Expo Autolinking وحدات المشروع المحلية داخل `./modules/` افتراضيًا إذا كان جذر الوحدة يحوي `expo-module.config.json` و`package.json`، ويمكن أن تقتصر قائمة المنصات على Android. تبقى ملفات Manifest الخاصة بالوحدة قابلة للدمج ضمن بناء Android.

مشاريع CNG لا ينبغي تعديل ملفات Android المولدة فيها يدويًا: Config Plugin يُنفذ أثناء `expo prebuild` ويعدل ملفات native generated بصورة قابلة لإعادة التوليد. بناء الموبايل المخصص يستخدم APK/Development Build، لا Expo Go.

المراجع الرسمية:
- [Expo Modules API overview](https://docs.expo.dev/modules/overview/)
- [Create a native module](https://docs.expo.dev/modules/native-module-tutorial/)
- [Expo Autolinking](https://docs.expo.dev/modules/autolinking/)
- [Config plugins introduction](https://docs.expo.dev/config-plugins/introduction/)
- [Config plugin mods](https://docs.expo.dev/config-plugins/mods/)

## حدود السلوك التفاعلي

المتطلب الحالي هو ألا تعترض نافذة overlay لمس اللعبة وألا تستخدم حركة الإصبع لتحديد اتجاه الخط. التصميم الحالي يضبط نافذة الرسم على `FLAG_NOT_TOUCHABLE` وعتامة أقل من الحد المستخدم لتمرير اللمس في Android الحديث؛ يلزم إثبات السلوك فعليًا على جهاز Android. التطبيق لا يضغط أزرار اللعبة ولا يحقن مدخلات آلية. مصدر ظهور الخط نفسه ما زال غير محسوم حتى يصل فيديو المرجع الذي وعد به المستخدم.


## مسار AccessibilityService السابق (ملغى)

كان المسار السابق يزيل نافذة overlay بعد ACTION_UP ثم يعيد إرسال stroke عبر `dispatchGesture` من AccessibilityService؛ أُلغي هذا التصميم لأنه لم يمرر اللمسات مباشرة، وأربك تفاعل المستخدم مع اللعبة، ولم يكن مطلوبًا بعد توضيح المستخدم الأخير. تبقى المراجع أدناه للتاريخ فقط ولا تمثل متطلبًا أو تعليمات تنفيذ للمسار الحالي.

المصدر: [AccessibilityService Android reference](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)
