# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class com.dextral.fileshare.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
# NanoHTTPD
-keep class fi.iki.elonen.** { *; }
