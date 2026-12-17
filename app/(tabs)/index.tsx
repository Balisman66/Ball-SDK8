import { useCallback, useEffect, useState } from "react";
import {
  ActivityIndicator,
  Alert,
  AppState,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from "react-native";
import { Image } from "expo-image";
import { SafeAreaView } from "react-native-safe-area-context";

import {
  getStatus,
  openOverlaySettings,
  requestScreenCapture,
  startOverlay,
  minimizeOverlay,
  showOverlay,
  stopOverlay,
  type AimOverlayStatus,
} from "../../modules/santa-aim-overlay/src";

const EMPTY_STATUS: AimOverlayStatus = {
  platformSupported: false,
  overlayPermissionGranted: false,
  overlayRunning: false,
  floatingControlVisible: false,
  screenCaptureRunning: false,
};

export default function HomeScreen() {
  const [status, setStatus] = useState<AimOverlayStatus>(EMPTY_STATUS);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const isAndroid = Platform.OS === "android";

  const refreshStatus = useCallback(async () => {
    // Do not invoke the native bridge from the web UI. The .web module is also a safe stub.
    if (Platform.OS !== "android") {
      setStatus(EMPTY_STATUS);
      return;
    }
    try {
      setStatus(await getStatus());
    } catch (error) {
      setNotice(error instanceof Error ? error.message : "تعذّر التحقق من حالة Android.");
    }
  }, []);

  useEffect(() => {
    const initialRefresh = setTimeout(() => void refreshStatus(), 0);
    const subscription = AppState.addEventListener("change", (state) => {
      if (state === "active") void refreshStatus();
    });
    return () => {
      clearTimeout(initialRefresh);
      subscription.remove();
    };
  }, [refreshStatus]);

  const runAction = async (action: () => Promise<unknown>, successMessage?: string) => {
    if (!isAndroid) {
      setNotice("هذه الميزة متاحة في بناء Android أصلي فقط، وليست متاحة على الويب أو Expo Go.");
      return;
    }
    setBusy(true);
    setNotice("");
    try {
      await action();
      if (successMessage) setNotice(successMessage);
      await new Promise((resolve) => setTimeout(resolve, 150));
      await refreshStatus();
    } catch (error) {
      const message = error instanceof Error ? error.message : "تعذّر تنفيذ الإجراء.";
      setNotice(message);
      Alert.alert("تعذّر إكمال الإجراء", message);
    } finally {
      setBusy(false);
    }
  };

  const toggleOverlay = () => {
    if (status.overlayRunning || status.floatingControlVisible) {
      void runAction(async () => {
        await stopOverlay();
        await new Promise((resolve) => setTimeout(resolve, 500));
        const latest = await getStatus();
        if (latest.overlayRunning || latest.floatingControlVisible) {
          throw new Error("خدمة Android لم تتوقف بعد. أعد المحاولة أو استخدم «إيقاف» في إشعار الخدمة.");
        }
      }, "تم إيقاف الخدمة والفقاعة العائمة.");
      return;
    }
    if (!status.overlayPermissionGranted || !status.screenCaptureRunning) {
      setNotice("امنح إذن الظهور فوق التطبيقات، ثم وافق على مشاركة الشاشة لهذه الجلسة.");
      return;
    }
    void runAction(async () => {
      await startOverlay();
      await new Promise((resolve) => setTimeout(resolve, 500));
      if (!(await getStatus()).overlayRunning) {
        throw new Error("لم تبدأ طبقة التصويب. راجع حالة الخدمة والأذونات ثم حاول مرة أخرى.");
      }
    }, "بدأت طبقة الرسم غير المستقبلة للمس؛ صُممت لتمرير اللمس إلى اللعبة، لكن يلزم اختباره على الجهاز. التصغير والإيقاف متاحان من الإشعار.");
  };

  const toggleOverlayVisibility = () => {
    if (status.overlayRunning) {
      void runAction(async () => {
        await minimizeOverlay();
        await new Promise((resolve) => setTimeout(resolve, 500));
        if (!(await getStatus()).floatingControlVisible) {
          throw new Error("لم تظهر الفقاعة. تحقق من إذن الظهور فوق التطبيقات ومن استمرار خدمة Android.");
        }
      }, "تم تصغير الطبقة؛ اضغط الفقاعة الصغيرة فوق اللعبة لإظهارها مجددًا.");
    } else if (status.floatingControlVisible) {
      void runAction(async () => {
        await showOverlay();
        await new Promise((resolve) => setTimeout(resolve, 500));
        if (!(await getStatus()).overlayRunning) {
          throw new Error("لم تظهر طبقة التصويب. تحقق من إذن الظهور واستمرار موافقة التقاط الشاشة.");
        }
      }, "أُعيد إظهار طبقة التصويب.");
    }
  };

  const permissionRow = (title: string, description: string, granted: boolean) => (
    <View style={styles.permissionRow}>
      <View style={[styles.statusDot, granted ? styles.dotGranted : styles.dotMissing]} />
      <View style={styles.permissionCopy}>
        <Text style={styles.permissionTitle}>{title}</Text>
        <Text style={styles.permissionDescription}>{description}</Text>
      </View>
      <Text style={[styles.permissionState, granted ? styles.stateGranted : styles.stateMissing]}>
        {granted ? "مفعّل" : "غير مفعّل"}
      </Text>
    </View>
  );

  return (
    <SafeAreaView style={styles.safeArea}>
      <ScrollView contentContainerStyle={styles.content} showsVerticalScrollIndicator={false}>
        <View style={styles.topLine}>
          <View style={styles.brandMark}><Text style={styles.brandMarkText}>S</Text></View>
          <Text style={styles.eyebrow}>مساعد تصويب بصري</Text>
          <View style={styles.livePill}>
            <View style={[styles.liveDot, (status.overlayRunning || status.floatingControlVisible) && styles.liveDotOn]} />
            <Text style={styles.liveText}>{status.overlayRunning ? "التصويب ظاهر" : status.floatingControlVisible ? "فقاعة جاهزة" : "متوقف"}</Text>
          </View>
        </View>

        <Text style={styles.title}>Santa claus</Text>
        <Text style={styles.subtitle}>طبقة بصرية مصممة لتمرير اللمس إلى Pool Live Tour Max</Text>

        <View style={styles.coverCard}>
          <Image
            source={require("../../assets/images/user-cover.jpg")}
            style={styles.coverImage}
            contentFit="cover"
            transition={250}
            accessibilityLabel="غلاف تطبيق Santa claus"
          />
          <View style={styles.coverShade} />
          <View style={styles.coverCopy}>
            <Text style={styles.coverKicker}>إرشاد بصري فقط</Text>
            <Text style={styles.coverTitle}>اللمس للعبة مباشرة</Text>
            <Text style={styles.coverDescription}>هذه الصورة غلاف للتطبيق فقط، وليست مساحة لعب أو أداة تصويب.</Text>
          </View>
          <View style={styles.coverBall}><View style={styles.ballHighlight} /></View>
        </View>

        <View style={styles.sectionHeader}>
          <Text style={styles.sectionTitle}>إعداد Android</Text>
          <Pressable onPress={() => void refreshStatus()} hitSlop={8} accessibilityRole="button" accessibilityLabel="تحديث حالة الأذونات">
            <Text style={styles.refreshText}>تحقق من الحالة</Text>
          </Pressable>
        </View>

        <View style={styles.panel}>
          {permissionRow(
            "الظهور فوق التطبيقات",
            "SYSTEM_ALERT_WINDOW لإظهار الطبقة فوق اللعبة.",
            status.overlayPermissionGranted,
          )}
          <View style={styles.divider} />
          {permissionRow(
            "التقاط الشاشة لهذه الجلسة",
            "MediaProjection لمعاينة الطاولة والكرات؛ الموافقة مؤقتة وتطلب من النظام.",
            status.screenCaptureRunning,
          )}
        </View>
        {status.screenCaptureRunning ? (
          <View style={styles.detectionStatus}>
            <View style={[styles.statusDot, styles.dotGranted]} />
            <Text style={styles.detectionText}>مشاركة الشاشة تعمل. اتجاه النقاط يُقرأ من خط التوجيه الأبيض للبيضاء فقط، ثم يبدأ المسار من أول كرة يعترضها. السهم الملوّن وعصا التصويب لا يحددان الاتجاه. الدقة تجريبية.</Text>
          </View>
        ) : null}

        {!isAndroid && (
          <View style={styles.noticeCard}>
            <Text style={styles.noticeTitle}>Android فقط</Text>
            <Text style={styles.noticeBody}>الويب وExpo Go لا يستطيعان إنشاء نافذة Android عائمة أو التقاط الشاشة. استخدم APK / Development Build للاختبار.</Text>
          </View>
        )}

        <View style={styles.actions}>
          <Pressable
            style={({ pressed }) => [styles.secondaryButton, pressed && styles.pressed, !isAndroid && styles.disabledButton]}
            onPress={() => void runAction(openOverlaySettings, "ارجع إلى التطبيق بعد منح إذن الظهور فوق التطبيقات.")}
            accessibilityRole="button"
          >
            <Text style={styles.secondaryButtonText}>تمكين الظهور فوق التطبيقات</Text>
          </Pressable>
          <Pressable
            style={({ pressed }) => [styles.secondaryButton, pressed && styles.pressed, !isAndroid && styles.disabledButton]}
            onPress={() => void runAction(async () => {
              const accepted = await requestScreenCapture();
              if (!accepted) throw new Error("لم تتم الموافقة على التقاط الشاشة. لم يبدأ الالتقاط.");
            }, "بدأ التقاط الشاشة لهذه الجلسة بموافقتك.")}
            accessibilityRole="button"
          >
            <Text style={styles.secondaryButtonText}>مشاركة الشاشة لهذه الجلسة</Text>
          </Pressable>
        </View>

        <Pressable
          style={({ pressed }) => [styles.primaryButton, pressed && styles.pressed, (status.overlayRunning || status.floatingControlVisible) && styles.stopButton, (!isAndroid || busy) && styles.disabledButton]}
          onPress={toggleOverlay}
          disabled={busy || !isAndroid}
          accessibilityRole="button"
          accessibilityLabel={status.overlayRunning || status.floatingControlVisible ? "إيقاف الخدمة والفقاعة العائمة" : "تشغيل الطبقة العائمة"}
        >
          {busy ? <ActivityIndicator color="#0A1715" /> : <Text style={styles.primaryButtonText}>{status.overlayRunning || status.floatingControlVisible ? "إيقاف الخدمة والفقاعة" : "تشغيل الطبقة العائمة"}</Text>}
        </Pressable>

        {(status.overlayRunning || status.floatingControlVisible) ? (
          <Pressable
            style={({ pressed }) => [styles.secondaryButton, pressed && styles.pressed, busy && styles.disabledButton]}
            onPress={toggleOverlayVisibility}
            disabled={busy}
            accessibilityRole="button"
            accessibilityLabel={status.overlayRunning ? "تصغير طبقة التصويب إلى فقاعة" : "إظهار طبقة التصويب"}
          >
            <Text style={styles.secondaryButtonText}>{status.overlayRunning ? "إخفاء إلى فقاعة صغيرة" : "إظهار طبقة التصويب"}</Text>
          </Pressable>
        ) : null}
        {(status.overlayRunning || status.floatingControlVisible) ? (
          <Text style={styles.footer}>الفقاعة تظل ظاهرة ما دامت خدمة Android تعمل؛ إيقاف الخدمة أو إنهاء MediaProjection قد يتطلب إعادة التشغيل وموافقة النظام.</Text>
        ) : null}

        <View style={styles.warningCard}>
          <Text style={styles.warningTitle}>مهم قبل التشغيل</Text>
          <Text style={styles.warningBody}>التعديل يقرأ خط التوجيه الأبيض للبيضاء فقط، ويحدد أول كرة يعترضها، ثم يتوقع مسارها بنقاط سوداء حتى 500 نقطة مع انعكاسات هندسية مبسطة. يتجاهل سهم الكرة الهدف وعصا التصويب عند حساب الاتجاه. اختبر النسخة المعدلة على لعبتك؛ التسجيل المصوّر لا يثبت أداء الالتقاط على كل جهاز.</Text>
          <Text style={styles.stopHint}>استخدم زر الشاشة الرئيسية للتصغير أو الإظهار، أو إجراء «تصغير» و«إيقاف» في إشعار الخدمة أثناء اللعب.</Text>
        </View>

        {notice ? <Text style={styles.noticeText}>{notice}</Text> : null}
        <Text style={styles.footer}>يتطلب بناء Android أصليًا واختبارًا فعليًا. اتجاه الخطوط يعتمد على كشف خط اللعبة وقد لا يظهر إذا تعذر رصده؛ دقته غير مثبتة. ملفات المصدر متاحة للتعديل وإعادة البناء؛ APK ثنائي للتثبيت فقط.</Text>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: "#081311" },
  content: { paddingHorizontal: 20, paddingTop: 14, paddingBottom: 36, gap: 16 },
  topLine: { flexDirection: "row", alignItems: "center", gap: 10 },
  brandMark: { width: 34, height: 34, borderRadius: 12, backgroundColor: "#D9BC70", alignItems: "center", justifyContent: "center" },
  brandMarkText: { color: "#14221C", fontSize: 19, fontWeight: "900" },
  eyebrow: { flex: 1, color: "#A8B9AE", fontSize: 13, textAlign: "left" },
  livePill: { flexDirection: "row", alignItems: "center", gap: 7, paddingHorizontal: 10, paddingVertical: 7, backgroundColor: "#15231F", borderRadius: 20 },
  liveDot: { width: 7, height: 7, borderRadius: 4, backgroundColor: "#7A8580" },
  liveDotOn: { backgroundColor: "#50DBA6" },
  liveText: { color: "#DDE7E1", fontSize: 11, fontWeight: "600" },
  title: { color: "#F3F4ED", fontSize: 34, lineHeight: 40, fontWeight: "800", textAlign: "left", marginTop: 3 },
  subtitle: { color: "#ABBAB2", fontSize: 14, textAlign: "left", marginTop: -11 },
  coverCard: { height: 178, borderRadius: 22, overflow: "hidden", backgroundColor: "#18342A", justifyContent: "flex-end", marginTop: 3 },
  coverImage: { ...StyleSheet.absoluteFill, width: undefined, height: undefined },
  coverShade: { ...StyleSheet.absoluteFill, backgroundColor: "rgba(3,13,10,0.48)" },
  coverCopy: { padding: 18, gap: 5, maxWidth: "82%" },
  coverKicker: { color: "#E7CF91", fontSize: 11, fontWeight: "700", textAlign: "left" },
  coverTitle: { color: "#FFFDF5", fontSize: 21, lineHeight: 28, fontWeight: "800", textAlign: "left" },
  coverDescription: { color: "#E4E8DF", fontSize: 11, lineHeight: 17, textAlign: "left" },
  coverBall: { position: "absolute", right: 24, top: 23, width: 42, height: 42, borderRadius: 24, borderWidth: 2, borderColor: "#E5C879", backgroundColor: "rgba(6,20,17,0.54)", alignItems: "center", justifyContent: "center" },
  ballHighlight: { width: 9, height: 9, borderRadius: 5, backgroundColor: "#F0D995", opacity: 0.9 },
  sectionHeader: { flexDirection: "row", justifyContent: "space-between", alignItems: "center", marginTop: 2 },
  sectionTitle: { color: "#F0F4EC", fontSize: 17, fontWeight: "700", textAlign: "left" },
  refreshText: { color: "#5FDCB0", fontSize: 12, fontWeight: "700" },
  panel: { borderRadius: 18, backgroundColor: "#101F1B", borderWidth: 1, borderColor: "#21332D", paddingHorizontal: 15 },
  permissionRow: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 14 },
  statusDot: { width: 8, height: 8, borderRadius: 5 },
  dotGranted: { backgroundColor: "#56D8A7" },
  dotMissing: { backgroundColor: "#DCA85D" },
  permissionCopy: { flex: 1, gap: 4 },
  permissionTitle: { color: "#E8EEE8", fontSize: 14, fontWeight: "700", textAlign: "left" },
  permissionDescription: { color: "#91A49A", fontSize: 11, lineHeight: 16, textAlign: "left" },
  permissionState: { fontSize: 10, fontWeight: "700" },
  stateGranted: { color: "#63D8A8" },
  stateMissing: { color: "#E6BC70" },
  divider: { height: StyleSheet.hairlineWidth, backgroundColor: "#2A3A34" },
  actions: { gap: 9 },
  secondaryButton: { minHeight: 48, justifyContent: "center", alignItems: "center", paddingHorizontal: 15, borderRadius: 14, borderWidth: 1, borderColor: "#40584D", backgroundColor: "#12231D" },
  secondaryButtonText: { color: "#E7EFE7", fontSize: 13, fontWeight: "700", textAlign: "center" },
  primaryButton: { minHeight: 54, justifyContent: "center", alignItems: "center", borderRadius: 15, backgroundColor: "#62D4A4", marginTop: 1 },
  stopButton: { backgroundColor: "#E7B56F" },
  primaryButtonText: { color: "#092018", fontSize: 15, fontWeight: "900" },
  pressed: { opacity: 0.76 },
  disabledButton: { opacity: 0.48 },
  warningCard: { padding: 15, borderRadius: 16, backgroundColor: "#171F1C", borderWidth: 1, borderColor: "#35392C", gap: 7 },
  warningTitle: { color: "#E6C880", fontSize: 13, fontWeight: "800", textAlign: "left" },
  warningBody: { color: "#B9C5BC", fontSize: 11, lineHeight: 18, textAlign: "left" },
  stopHint: { color: "#E5E9DF", fontSize: 11, lineHeight: 16, fontWeight: "700", textAlign: "left" },
  detectionStatus: { flexDirection: "row", alignItems: "center", gap: 9, borderRadius: 13, paddingHorizontal: 12, paddingVertical: 10, backgroundColor: "#111E1A" },
  detectionText: { flex: 1, color: "#BDC9C1", fontSize: 11, lineHeight: 16, textAlign: "left" },
  noticeCard: { padding: 14, borderRadius: 15, backgroundColor: "#27251C", gap: 5 },
  noticeTitle: { color: "#E6C880", fontWeight: "800", textAlign: "left" },
  noticeBody: { color: "#C4C6BB", fontSize: 12, lineHeight: 18, textAlign: "left" },
  noticeText: { color: "#E8C984", fontSize: 12, lineHeight: 18, textAlign: "center" },
  footer: { color: "#718179", fontSize: 10, lineHeight: 16, textAlign: "center", paddingHorizontal: 6 },
});
