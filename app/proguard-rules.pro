# Keep methods exposed to the web page.
-keepclassmembers class com.violakrd.workspace.ViolaBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
