/*
 *    Copyright 2012 Werner Bayer
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package at.pardus.android.webview.gm.demo;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;

import at.pardus.android.webview.gm.model.ScriptId;
import at.pardus.android.webview.gm.store.ScriptStoreSQLite;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;
import at.pardus.android.webview.gm.store.ui.ScriptEditor;
import at.pardus.android.webview.gm.store.ui.ScriptList;
import at.pardus.android.webview.gm.store.ui.ScriptManagerActivity;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.Window;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.EmptyStackException;
import java.util.Stack;

/**
 * Implements all parts of the WebView GM library.
 */
public class WebViewGmImpl extends ScriptManagerActivity {

  private Stack<Integer> placeHistory = new Stack<Integer>();

  private OnBackInvokedCallback backCallback = null;

  private static final Integer LIST = 1;

  private static final Integer BROWSER = 2;

  @Override
  public void openScriptList() {
    if (scriptList == null) {
      if (scriptStore == null) {
        scriptStore = new ScriptStoreSQLite(this);
        scriptStore.open();
      }
      scriptList = new ScriptList(this, scriptStore);
    }
    setTitle(R.string.app_name);
    setContentView(scriptList.getScriptList(/* refresh= */ true));
    placeHistory.push(LIST);
  }

  @Override
  public void openScriptEditor(ScriptId scriptId) {
    if (scriptEditor == null) {
      if (scriptStore == null) {
        scriptStore = new ScriptStoreSQLite(this);
        scriptStore.open();
      }
      scriptEditor = new ScriptEditor(this, scriptStore);
    }
    setContentView(scriptEditor.getEditForm(scriptId));
    placeHistory.push(null);
  }

  @Override
  public void openScriptBrowser() {
    if (scriptBrowser == null) {
      if (scriptStore == null) {
        scriptStore = new ScriptStoreSQLite(this);
        scriptStore.open();
      }
      scriptBrowser = new ScriptBrowser(this, scriptStore, SettingsUtils.getHomePage(this));
    }
    setContentView(scriptBrowser.getBrowser());
    placeHistory.push(BROWSER);
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    MenuInflater inflater = getMenuInflater();
    inflater.inflate(R.menu.impl_menu, menu);
    return true;
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == R.id.menu_browse) {
      openScriptBrowser();
      return true;
    } else if (item.getItemId() == R.id.menu_list) {
      openScriptList();
      return true;
    } else {
      return super.onOptionsItemSelected(item);
    }
  }

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    registerBackCallback();
    requestWindowFeature(Window.FEATURE_PROGRESS);
    openScriptBrowser();
  }

  @Override
  protected void onResume() {
    if (scriptStore != null) {
      scriptStore.open();
    }
    if (scriptBrowser != null) {
      scriptBrowser.resume();
    }
    super.onResume();
  }

  @Override
  protected void onPause() {
    if (scriptBrowser != null) {
      SettingsUtils.setLastUrl(this, scriptBrowser.getCurrentUrl());
      // sniff-cdrm-js: keep page JS timers running while the
      // native player consumes the page's descrambled MSE output.
      if (!com.github.warren_bank.webmonkey.CdrmMseStream.isActive()
          && !com.github.warren_bank.webmonkey.TgStreamRelay.isActive()) {
        scriptBrowser.pause();
      }
    }
    if (scriptStore != null) {
      scriptStore.close();
    }
    super.onPause();
  }

  // 预见性返回（Android 13+）：新系统默认开启后系统不再分发
  // onBackPressed，只调注册的 OnBackInvokedCallback，没注册就直接
  // finish。API 33+ 注册回调、旧系统走 onBackPressed，两条路统一进
  // handleBackPressed（照影视主页 SpiderHomeActivity 已验证模式）。
  // Manifest 里本 Activity 已声明 enableOnBackInvokedCallback=true。
  private void registerBackCallback() {
    if (Build.VERSION.SDK_INT < 33) return;
    backCallback = new OnBackInvokedCallback() {
      @Override
      public void onBackInvoked() {
        if (!handleBackPressed()) finish();
      }
    };
    getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
  }

  @Override
  protected void onDestroy() {
    if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
      try {
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
      } catch (Throwable ignored) {
      }
      backCallback = null;
    }
    super.onDestroy();
  }

  @Override
  public void onBackPressed() {
    if (!handleBackPressed()) super.onBackPressed();
  }

  /** 系统返回统一处理（子类可覆写加自己的层，再调 super 本方法）。
   * 返回 true=已消费，false=根状态，调用方走默认退出。 */
  protected boolean handleBackPressed() {
    try {
      Integer thisPlace = placeHistory.pop();
      if (BROWSER.equals(thisPlace) && scriptBrowser.back()) {
        placeHistory.push(thisPlace);
      } else {
        while (true) {
          Integer prevPlace = placeHistory.pop();
          if (prevPlace == null || prevPlace.equals(thisPlace)) {
            continue;
          }
          if (LIST.equals(prevPlace)) {
            openScriptList();
            return true;
          }
          if (BROWSER.equals(prevPlace)) {
            openScriptBrowser();
            return true;
          }
        }
      }
      return true;
    } catch (EmptyStackException e) {
      return false;
    }
  }

  @Override
  public void setContentView(View view) {
    super.setContentView(view);

    // fix for Android 15+ edge-to-edge layout enforcement
    if ((view != null) && (Build.VERSION.SDK_INT >= 14))
      view.setFitsSystemWindows(true);
  }

}
