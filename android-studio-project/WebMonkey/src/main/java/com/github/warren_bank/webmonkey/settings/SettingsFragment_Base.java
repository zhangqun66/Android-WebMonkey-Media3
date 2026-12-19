package com.github.warren_bank.webmonkey.settings;

import com.github.warren_bank.webmonkey.R;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

public class SettingsFragment_Base extends PreferenceFragment implements SharedPreferences.OnSharedPreferenceChangeListener {

  private PreferenceCategory prefsCategory;

  private Preference customHomePagePref;
  private Preference customUserAgentPref;

  private boolean isVisible_customHomePagePref;
  private boolean isVisible_customUserAgentPref;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    addPreferences();

    prefsCategory       = (PreferenceCategory) findPreference(getString(R.string.pref_settings_key));

    customHomePagePref  = findPreference(getString(R.string.pref_custom_homepage_key));
    customUserAgentPref = findPreference(getString(R.string.pref_custom_useragent_key));

    isVisible_customHomePagePref  = true;
    isVisible_customUserAgentPref = true;

    initCustomPrefs();
    initAiPrefs();

    getPrefs().registerOnSharedPreferenceChangeListener(this);
    // settings-branch-open-fix1: 菜单分支直达对应设置页。
    try {
      String branch = getActivity().getIntent().getStringExtra("settings_pref");
      if (branch == null) branch = getActivity().getIntent().getStringExtra("settings_branch");
      if (branch != null) {
        final Preference screen = findPreference(branch);
        if (screen != null) {
          new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
              try {
                onPreferenceTreeClick(getPreferenceScreen(), screen);
              } catch (Throwable ignored) {}
            }
          });
        }
      }
    } catch (Throwable ignored) {}
  }

  // -------------------------------------------------------
  // “影视与 AI”分类的 AI 三项：值存 spider_ui 的 stt_ai_* 原键，
  // 与播放页 ⚙ 播放设置里同一份（那边只在纯音频时显示，这边随时
  // 可改）。默认值与 SpiderMpvPlayerActivity.loadSttAiPrefs 一致。
  // -------------------------------------------------------

  private static final String AI_PREFS = "spider_ui";
  private static final String AI_DEFAULT_BASE_URL = "https://apihub.agnes-ai.com/v1";
  private static final String AI_DEFAULT_MODEL = "agnes-3.0-flash";

  private Preference aiBaseUrlPref;
  private Preference aiKeyPref;
  private Preference aiModelPref;

  private SharedPreferences getAiPrefs() {
    return getActivity().getSharedPreferences(AI_PREFS, Context.MODE_PRIVATE);
  }

  private void initAiPrefs() {
    aiBaseUrlPref = findPreference(getString(R.string.pref_ai_base_url_key));
    aiKeyPref     = findPreference(getString(R.string.pref_ai_key_key));
    aiModelPref   = findPreference(getString(R.string.pref_ai_model_key));

    bindAiPref(aiBaseUrlPref, 0);
    bindAiPref(aiKeyPref, 1);
    bindAiPref(aiModelPref, 2);
    refreshAiSummaries();
    // settings-categories-fix1: 阅读分支入口，进阅读界面设置。
    Preference readingPref = findPreference("pref_reading_open");
    if (readingPref != null) {
      readingPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
        @Override
        public boolean onPreferenceClick(Preference preference) {
          try {
            startActivity(new android.content.Intent(getActivity(),
                    com.github.warren_bank.webmonkey.reading.ReadingHomeActivity.class));
          } catch (Throwable ignored) {
          }
          return true;
        }
      });
    }
  }

  private void bindAiPref(Preference pref, final int kind) {
    if (pref == null) return;
    pref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
      @Override
      public boolean onPreferenceClick(Preference preference) {
        showAiInput(kind);
        return true;
      }
    });
  }

  /** 摘要：地址只留 host、Key 只显示已设置/未设置（不回显）、模型显示全名。 */
  private void refreshAiSummaries() {
    try {
      SharedPreferences p = getAiPrefs();
      String baseUrl = p.getString("stt_ai_base_url", AI_DEFAULT_BASE_URL);
      if (baseUrl == null || baseUrl.length() == 0) baseUrl = AI_DEFAULT_BASE_URL;
      String shortUrl = baseUrl.replace("https://", "").replace("http://", "");
      if (shortUrl.length() > 32) shortUrl = shortUrl.substring(0, 32) + "...";
      if (aiBaseUrlPref != null) aiBaseUrlPref.setSummary(shortUrl);

      String key = p.getString("stt_ai_key", "");
      if (aiKeyPref != null)
        aiKeyPref.setSummary(key != null && key.length() > 0 ? "已设置" : "未设置");

      String model = p.getString("stt_ai_model", AI_DEFAULT_MODEL);
      if (model == null || model.length() == 0) model = AI_DEFAULT_MODEL;
      if (aiModelPref != null) aiModelPref.setSummary(model);
    } catch (Throwable ignored) {
    }
  }

  /** AI 设置输入框：0=地址，1=Key，2=模型（同播放页 showSttAiInput）。 */
  private void showAiInput(final int kind) {
    final String prefKey;
    String title;
    String cur;
    SharedPreferences p = getAiPrefs();
    if (kind == 0) {
      prefKey = "stt_ai_base_url";
      title = getString(R.string.pref_ai_base_url_title);
      cur = p.getString(prefKey, AI_DEFAULT_BASE_URL);
    } else if (kind == 1) {
      prefKey = "stt_ai_key";
      title = getString(R.string.pref_ai_key_title);
      cur = p.getString(prefKey, "");
    } else {
      prefKey = "stt_ai_model";
      title = getString(R.string.pref_ai_model_title);
      cur = p.getString(prefKey, AI_DEFAULT_MODEL);
    }

    final EditText et = new EditText(getActivity());
    et.setText(cur == null ? "" : cur);
    et.setSingleLine(true);
    et.setTextSize(14);
    int pad = Math.round(16 * getResources().getDisplayMetrics().density);
    et.setPadding(pad, pad, pad, pad);

    AlertDialog.Builder b = new AlertDialog.Builder(getActivity());
    b.setTitle(title);
    b.setView(et);
    b.setPositiveButton("保存", new DialogInterface.OnClickListener() {
      @Override
      public void onClick(DialogInterface dialog, int which) {
        String v = et.getText() == null ? "" : et.getText().toString().trim();
        if (kind == 0 && v.length() == 0) v = AI_DEFAULT_BASE_URL;
        if (kind == 2 && v.length() == 0) v = AI_DEFAULT_MODEL;
        try {
          getAiPrefs().edit().putString(prefKey, v).apply();
        } catch (Throwable ignored) {
        }
        refreshAiSummaries();
      }
    });
    b.setNegativeButton("取消", null);
    try { b.show(); } catch (Throwable ignored) { }
  }

  @Override
  public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
    View view = super.onCreateView(inflater, container, savedInstanceState);

    // fix for Android 15+ edge-to-edge layout enforcement
    if ((view != null) && (Build.VERSION.SDK_INT >= 14))
      view.setFitsSystemWindows(true);

    return view;
  }

  @Override
  public void onDestroyView() {
    super.onDestroyView();

    getPrefs().unregisterOnSharedPreferenceChangeListener(this);
  }

  protected void addPreferences() {
    addPreferencesFromResource(R.xml.preferences);
  }

  private void initCustomPrefs() {
    SharedPreferences prefs = getPrefs();

    updateVisibilityOf_customHomePagePref(prefs);
    updateVisibilityOf_customUserAgentPref(prefs);
  }

  private SharedPreferences getPrefs() {
    return getPreferenceManager().getSharedPreferences();
  }

  private void updateVisibilityOf_customHomePagePref(SharedPreferences prefs) {
    String pref_value = SettingsUtils.getUnresolvedHomePageValue(getApplicationContext(), prefs);

    if (pref_value.equals(getString(R.string.pref_custom_homepage_key))) {
      // ensure that Custom URL text preference is: visible

      if (!isVisible_customHomePagePref) {
        prefsCategory.addPreference(customHomePagePref);
        isVisible_customHomePagePref = true;
      }
    }
    else {
      // ensure that Custom URL text preference is: hidden

      if (isVisible_customHomePagePref) {
        prefsCategory.removePreference(customHomePagePref);
        isVisible_customHomePagePref = false;
      }
    }
  }

  private void updateVisibilityOf_customUserAgentPref(SharedPreferences prefs) {
    String pref_value = SettingsUtils.getUnresolvedUserAgentValue(getApplicationContext(), prefs);

    if (pref_value.equals(getString(R.string.pref_custom_useragent_key))) {
      // ensure that Custom User Agent text preference is: visible

      if (!isVisible_customUserAgentPref) {
        prefsCategory.addPreference(customUserAgentPref);
        isVisible_customUserAgentPref = true;
      }
    }
    else {
      // ensure that Custom User Agent text preference is: hidden

      if (isVisible_customUserAgentPref) {
        prefsCategory.removePreference(customUserAgentPref);
        isVisible_customUserAgentPref = false;
      }
    }
  }

  private Context getApplicationContext() {
    return getActivity().getApplicationContext();
  }

  // -------------------------------------------------------
  // implementation:
  //   SharedPreferences.OnSharedPreferenceChangeListener
  // -------------------------------------------------------

  @Override
  public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
    if ((key == null) || key.isEmpty()) return;

    if (key.equals(getString(R.string.pref_homepage_key))) {
      updateVisibilityOf_customHomePagePref(prefs);
      return;
    }

    if (key.equals(getString(R.string.pref_useragent_key))) {
      updateVisibilityOf_customUserAgentPref(prefs);
      WebViewSettingsMgr.updateUserAgent();
      return;
    }

    if (key.equals(getString(R.string.pref_custom_useragent_key))) {
      WebViewSettingsMgr.updateUserAgent();
      return;
    }

    if (key.equals(getString(R.string.pref_enableremotedebugger_key))) {
      WebViewSettingsMgr.updateRemoteDebugger();
      return;
    }
  }
}
