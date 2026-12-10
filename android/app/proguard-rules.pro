# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# 保留应用入口
-keep class app.clouddrop.android.** { *; }

# Kotlin 协程
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }

# 不打印敏感信息
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}
