# Add ProGuard rules here that should be consumed by the referencing app.

# --- Preserve Scuba SmartCard classes used by JMRTD ---
-keep class net.sf.scuba.** { *; }

# --- Preserve JMRTD classes ---
# Also keeps the private fields ChipFiles reaches by reflection:
# PassportService.rootFileSystem and appletFileSystem, and DefaultFileSystem.service.
-keep class org.jmrtd.** { *; }

# --- Preserve BouncyCastle (required for crypto, ASN.1, SecureRandom, etc.) ---
-keep class org.bouncycastle.** { *; }

# BouncyCastle's LDAP cert store and DANE fetcher refer to JNDI, which Android
# does not have. Neither is reachable from this library; without this, R8
# stops on the missing classes in any app that minifies.
-dontwarn javax.naming.**

# The library's own classes need no blanket keep: nothing in it is reached by
# reflection. Its Passport and report types are @Parcelize, and Parcel finds
# CREATOR by name, so that field must survive in apps whose R8 setup does not
# already keep it (proguard-android-optimize.txt does).
-keepclassmembers class io.github.munkchunk.passportreader.** implements android.os.Parcelable {
    public static final ** CREATOR;
}
