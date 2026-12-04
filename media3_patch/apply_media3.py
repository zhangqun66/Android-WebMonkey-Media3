#!/usr/bin/env python3
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROJECT = ROOT / "android-studio-project"
APP = PROJECT / "WebMonkey"
JAVA = APP / "src/main/java/com/github/warren_bank/webmonkey"

def replace_once(path, old, new):
    data = path.read_text(encoding="utf-8")
    if new.strip() in data:
        print("已存在，跳过：" + str(path.relative_to(ROOT)))
        return
    count = data.count(old)
    if count != 1:
        raise SystemExit("定位失败：%s，命中次数=%d" % (path, count))
    path.write_text(data.replace(old, new, 1), encoding="utf-8")
    print("已修改：" + str(path.relative_to(ROOT)))

replace_once(
    APP / "build.gradle",
    "dependencies {\n  implementation project(':webview-gm-lib')",
    '''dependencies {
  implementation 'androidx.media3:media3-exoplayer:1.5.1'
  implementation 'androidx.media3:media3-exoplayer-hls:1.5.1'
  implementation 'androidx.media3:media3-ui:1.5.1'
  implementation project(':webview-gm-lib')'''
)

replace_once(PROJECT / "constants.gradle",
             "minSdkVersion       = 11",
             "minSdkVersion       = 23")

replace_once(
    APP / "src/main/AndroidManifest.xml",
    '    <activity\\n      android:name=".settings.SettingsActivity"',
    '''    <activity
      android:name=".Media3PlayerActivity"
      android:configChanges="keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|uiMode"
      android:screenOrientation="sensor"
      android:exported="false" />

    <activity
      android:name=".settings.SettingsActivity"'''
)

replace_once(
    JAVA / "BrowserActivity_Base.java",
    "    webView.setWebChromeClient(webChromeClient);",
    '''    webView.setWebChromeClient(webChromeClient);
    webView.addJavascriptInterface(new Media3Bridge(this, webView), "WebMonkeyMedia3");'''
)

client_insert = r'''  @Override
  public void onPageFinished(WebView view, String url) {
    super.onPageFinished(view, url);
    view.evaluateJavascript(INSTALL_MEDIA3_BRIDGE, null);
  }

  private static final String INSTALL_MEDIA3_BRIDGE =
      "(function(){"
    + "if(window.__webMonkeyMedia3Installed)return;"
    + "window.__webMonkeyMedia3Installed=true;"
    + "function handoff(v){if(!v||v.__webMonkeyMedia3Sent)return;"
    + "var u=v.currentSrc||v.src||'';if(!/^https?:\\/\\//i.test(u))return;"
    + "v.__webMonkeyMedia3Sent=true;try{v.pause();}catch(e){}"
    + "try{window.WebMonkeyMedia3.play(u,location.href,navigator.userAgent);}"
    + "catch(e){v.__webMonkeyMedia3Sent=false;}}"
    + "function watch(v){if(!v||v.__webMonkeyMedia3Watching)return;"
    + "v.__webMonkeyMedia3Watching=true;"
    + "v.addEventListener('play',function(){handoff(v);},true);"
    + "v.addEventListener('click',function(){setTimeout(function(){if(!v.paused)handoff(v);},80);},true);}"
    + "function scan(n){if(!n||!n.querySelectorAll)return;"
    + "if(n.tagName&&n.tagName.toLowerCase()==='video')watch(n);"
    + "var a=n.querySelectorAll('video');for(var i=0;i<a.length;i++)watch(a[i]);}"
    + "scan(document);try{new MutationObserver(function(rs){for(var i=0;i<rs.length;i++)"
    + "for(var j=0;j<rs[i].addedNodes.length;j++)scan(rs[i].addedNodes[j]);"
    + "}).observe(document.documentElement||document,{childList:true,subtree:true});}catch(e){}"
    + "})();";

  @Override
  public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {'''

replace_once(
    JAVA / "WmScriptBrowserWebViewClient_Base.java",
    "  @Override\n  public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {",
    client_insert
)

for filename in ("Media3Bridge.java", "Media3PlayerActivity.java"):
    src = Path(__file__).resolve().parent / "src" / filename
    dst = JAVA / filename
    if not dst.exists():
        dst.write_text(src.read_text(encoding="utf-8"), encoding="utf-8")
        print("新增：" + str(dst.relative_to(ROOT)))
    else:
        print("已存在，跳过：" + filename)

print("补丁应用完成。")
