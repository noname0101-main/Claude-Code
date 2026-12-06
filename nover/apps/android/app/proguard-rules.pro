# gomobile-generated classes are called from native code (the engine AAR
# also ships these rules; kept here so a stripped AAR cannot break release).
-keep class go.** { *; }
-keep class net.nover.engine.** { *; }

# kotlinx.serialization: keep generated serializers of the API models.
-keepclassmembers @kotlinx.serialization.Serializable class net.nover.android.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class net.nover.android.**$$serializer { *; }
