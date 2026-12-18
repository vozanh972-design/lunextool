# ============================================================================
# ProGuard / R8 Full Obfuscation & Anti-Decompilation Configuration
# Che giấu triệt để tên file nguồn thật, cấu trúc package và class trong classes.dex
# ============================================================================

-obfuscationdictionary dict_random.txt
-classobfuscationdictionary dict_random.txt
-packageobfuscationdictionary dict_random.txt

-dontusemixedcaseclassnames
-allowaccessmodification
-overloadaggressively
-repackageclasses ''
-optimizationpasses 10

# Xáo trộn và làm phẳng cấu trúc opcode bên trong hàm (Smali Control Flow & Inlining)
-mergeinterfacesaggressively

# Ẩn/xóa hoàn toàn tên file nguồn thật (.kt / .java) khỏi toàn bộ DEX
-renamesourcefileattribute ''

# Loại bỏ các chuỗi kiểm tra nội bộ Kotlin có chứa tên tham số / file
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkExpressionValueIsNotNull(...);
    public static void checkParameterIsNotNull(...);
    public static void throwUninitializedPropertyAccessException(...);
}

# Loại bỏ Log ở bản release
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
}

# ============================================================================
# Bảo toàn an toàn 100% Logic ứng dụng (Reflection, Serialization, JNI, Models)
# ============================================================================

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Giữ nguyên các Model dữ liệu & SerializedName để JSON parse chính xác 100%
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
    @com.google.gson.annotations.SerializedName <fields>;
}

-keep class com.cayxu.app.data.model.** { *; }
-keep class com.cayxu.app.data.local.** { *; }
-keep class com.cayxu.app.data.repository.** { *; }
-keep class com.cayxu.app.facebook.** { *; }
-keep class com.cayxu.app.automation.** { *; }
-keep class com.cayxu.app.instagram.** { *; }

-keep class com.cayxu.app.util.** { *; }

# Giữ nguyên cầu nối Native JNI cho C++ FindClass liên kết thành công
-keepclassmembers class * {
    native <methods>;
}
-keep class com.cayxu.app.util.NativeSecurity {
    native <methods>;
    *;
}
-keep class com.cayxu.app.ui.home.NativeBannerBridge {
    native <methods>;
    *;
}
-keep class com.cayxu.app.ui.screens.golike.GolikeNativeBridge {
    native <methods>;
    *;
}

# Giữ nguyên các hàm kết nối JavaScript trong WebView của Golike và toàn hệ thống
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Giữ nguyên các Model dữ liệu Golike khi parse JSON / SharedPreferences
-keep class com.cayxu.app.ui.screens.golike.GolikeSession { *; }
-keep class com.cayxu.app.ui.screens.golike.GolikeAccount { *; }
-keep class com.cayxu.app.ui.screens.golike.GolikeAccountItem { *; }

# WorkManager & Android Components (Activities, Services, Accessibility, Receivers)
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class * extends androidx.work.Worker { *; }
-keep class * extends android.app.Activity { *; }
-keep class * extends android.app.Application { *; }
-keep class * extends android.app.Service { *; }
-keep class * extends android.accessibilityservice.AccessibilityService { *; }
-keep class * extends android.content.BroadcastReceiver { *; }

# Thư viện mạng & mã hóa
-dontwarn okhttp3.**
-dontwarn retrofit2.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
