# Keep Go/gomobile Xray-core bindings
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn libv2ray.**
-dontwarn go.**

# Keep HevSocks5Tunnel JNI entry point
-keep class hev.htproxy.TProxyService { *; }
-dontwarn hev.htproxy.**

# Keep Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.fastxray.vpn.**$$serializer { *; }
-keepclassmembers class com.fastxray.vpn.** {
    *** Companion;
}
