# Preserve kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.cdstore.app.data.remote.**$$serializer { *; }
-keep,includedescriptorclasses class com.cdstore.app.data.backup.**$$serializer { *; }
-keep,includedescriptorclasses class com.cdstore.app.ui.navigation.**$$serializer { *; }
-keep,includedescriptorclasses class com.cdstore.app.ui.about.**$$serializer { *; }
-keepclassmembers class com.cdstore.app.data.remote.** {
    *** Companion;
}
-keepclassmembers class com.cdstore.app.data.backup.** {
    *** Companion;
}
-keepclassmembers class com.cdstore.app.ui.navigation.** {
    *** Companion;
}
-keepclassmembers class com.cdstore.app.ui.about.** {
    *** Companion;
}
