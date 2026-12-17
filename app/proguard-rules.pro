-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class com.savewave.app.**$$serializer { *; }
-keepclassmembers class com.savewave.app.** {
    *** Companion;
}

-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

-keep class org.jaudiotagger.tag.id3.framebody.** { *; }
-keep class org.jcodec.containers.mp4.boxes.** { *; }
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.swing.**
-dontwarn sun.security.**
