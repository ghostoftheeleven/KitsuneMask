# LibADB discovers the public Conscrypt implementation by name for pairing.
-keep class org.conscrypt.OpenSSLProvider { public <init>(...); }
-keep class org.conscrypt.Conscrypt { public *; }
# Only referenced by Conscrypt's KitKat and pre-KitKat socket adapters. minSdk is 24.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
