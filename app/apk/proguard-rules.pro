# Excessive obfuscation
-flattenpackagehierarchy

# Public entry points launched by name through app_process.
-keep class dev.kitsunemask.bridge.service.ServiceMain { public static void main(java.lang.String[]); }
-keep class dev.kitsunemask.bridge.service.UserServiceMain { public static void main(java.lang.String[]); }
-keep class moe.shizuku.api.BinderContainer { *; }
