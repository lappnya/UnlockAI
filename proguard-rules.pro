# Xposed / LSPosed compileOnly stubs
-dontwarn de.robv.android.xposed.**

# Keep Xposed entry and all UnlockAI classes/members intact for Hook reflection & UI stability
-keep class com.lapp.unlockai.HookEntry { *; }
-keep class com.lapp.unlockai.** { *; }

# Keep One UI / SESL widgets, layouts, preferences, and Samsung reflection helpers
-keep class dev.oneuiproject.oneui.widget.** { *; }
-keep class dev.oneuiproject.oneui.layout.** { *; }
-keep class dev.oneuiproject.oneui.preference.** { *; }
-keep class androidx.reflect.** { *; }
-keep class androidx.preference.** { public <init>(...); }
-keep class * extends androidx.preference.Preference { public <init>(...); }
-keep class * extends androidx.fragment.app.Fragment { public <init>(); }

# Suppress warnings for unused transitive libs (MLKit/CameraX/GMS) and Samsung SEP hidden APIs
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn androidx.camera.**
-dontwarn com.samsung.**
-dontwarn android.**.Sem*
