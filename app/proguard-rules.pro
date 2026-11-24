# RadarHUD R8 / ProGuard Release Hardening Rules

# Preserve readable stack traces (with stripped original filenames)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Keep Android manifest components (Services, Receivers, Activities, Application)
-keep class com.example.RadarHudApplication { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.service.RadarForegroundService { *; }
-keep class com.example.service.UnidenThreatSummaryService { *; }
-keep class com.example.sabre.SabreBroadcastReceiver { *; }
-keep class com.example.auto.RadarCarAppService { *; }
-keep class com.example.auto.** extends androidx.car.app.Screen { *; }
-keep class com.example.auto.** extends androidx.car.app.Session { *; }

# Android Auto Car App Library reflection & IPC models
-keep class androidx.car.app.** { *; }
-dontwarn androidx.car.app.**

# Room Database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.example.db.** { *; }
-dontwarn androidx.room.paging.**

# osmdroid map tiles & reflection-loaded tile providers
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# OkHttp & Kotlin Coroutines optional runtime platform checks
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlinx.coroutines.**

# Firebase AI Logic, App Check, and Play Services Location
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**

# Keep DataStore protobuf / preference classes
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# Wear OS Wearable Data Layer & Remote Interactions
-keep class com.example.wear.PhoneWearListenerService { *; }
-keep class com.google.android.gms.wearable.** { *; }
-keep class androidx.wear.remote.interactions.** { *; }
-dontwarn com.google.android.gms.wearable.**
-dontwarn androidx.wear.**

# Keep Kotlin Metadata for reflection/JSON/Compose runtime stability
-keep class kotlin.Metadata { *; }
