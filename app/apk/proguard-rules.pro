# Excessive obfuscation
-flattenpackagehierarchy

# Public entry point of the fixed, time-limited package integration.
-keep class dev.kitsunemask.bridge.packages.PackageLink { public static void main(java.lang.String[]); }
-keep class moe.shizuku.api.BinderContainer { *; }
