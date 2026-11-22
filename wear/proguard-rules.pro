# RadarHUD Wear OS Companion R8 / ProGuard Rules

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

-keep class com.example.wear.WearMainActivity { *; }
-keep class com.example.wear.WearDataListenerService { *; }
-keep class com.google.android.gms.wearable.** { *; }
-dontwarn com.google.android.gms.wearable.**
-dontwarn androidx.wear.**
-keep class kotlin.Metadata { *; }
