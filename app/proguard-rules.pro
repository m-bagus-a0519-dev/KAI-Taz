-keepattributes *Annotation*,JavascriptInterface,Signature,InnerClasses,EnclosingMethod

# Keep kotlinx.serialization models
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}

# Keep WebView JavascriptInterface bridges
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.kaitaz.app.engine.JsSandbox$* {
    @android.webkit.JavascriptInterface <methods>;
}

# Ignore harmless warnings from optional/legacy dependencies
-dontwarn com.caverock.androidsvg.**
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.awt.**
