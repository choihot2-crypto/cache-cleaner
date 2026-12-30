# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in $ANDROID_HOME/tools/proguard/proguard-android.txt

# Keep the accessibility service entry point referenced from the manifest.
-keep class com.modeline.cachecleaner.CleanerAccessibilityService { *; }
-keep class com.modeline.cachecleaner.MainActivity { *; }
-keep class com.modeline.cachecleaner.CleanQueue { *; }
