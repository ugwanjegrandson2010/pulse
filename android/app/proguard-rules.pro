# Pulse Android keeps R8 on for release. kotlinx.serialization and the core model are the only
# reflective surfaces; everything else is plain code.

-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

# kotlinx.serialization: keep generated serializers for the bundle/manifest model in :core.
-keepclassmembers class dev.pulse.core.** {
    *** Companion;
}
-keepclasseswithmembers class dev.pulse.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# The probe reads /proc and reflects nothing.
-dontwarn java.lang.management.**
