# Android registers manifest components via the generated keep rules. Only
# these methods are invoked by name from WebView JavaScript.
-keepattributes RuntimeVisibleAnnotations
-keepclassmembers class dev.zero.browser.** {
    @android.webkit.JavascriptInterface <methods>;
}
