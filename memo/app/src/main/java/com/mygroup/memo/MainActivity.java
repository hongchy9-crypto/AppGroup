package com.mygroup.memo;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;

import org.json.JSONObject;

import java.util.Collections;

/**
 * 내 메모 — 화면과 동기화는 memoweb/index.html (PC 웹페이지와 같은 파일)이 맡고,
 * 이 화면은 그것을 띄우고 휴대폰의 구글 계정으로 드라이브 사용 허락(토큰)을 받아 넘겨 줌.
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String START = "https://" + HOST + "/assets/index.html";
    private static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private static final int REQ_FILE = 1, REQ_AUTH = 2;

    private WebView web;
    private ValueCallback<Uri[]> fileCb;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                return loader.shouldInterceptRequest(req.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                // 메모 안의 링크는 브라우저로 열기
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(Intent.createChooser(i, "이미지 선택"), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        web.addJavascriptInterface(new Bridge(), "MemoApp");
        if (saved != null) web.restoreState(saved);
        else web.loadUrl(START);
    }

    /** 웹 화면에서 부르는 함수들 */
    private class Bridge {
        @JavascriptInterface
        public void requestToken(boolean interactive) {
            runOnUiThread(() -> authorize(interactive));
        }

        @JavascriptInterface
        public String version() {
            return "1.0";
        }
    }

    /** 드라이브 사용 허락 받기. 이미 허락했으면 창 없이 바로 토큰이 옴 */
    private void authorize(boolean interactive) {
        AuthorizationRequest req = AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(SCOPE)))
                .build();
        Identity.getAuthorizationClient(this).authorize(req)
                .addOnSuccessListener(r -> {
                    if (r.hasResolution()) {
                        if (!interactive) { sendToken(null, "login"); return; }
                        try {
                            startIntentSenderForResult(r.getPendingIntent().getIntentSender(), REQ_AUTH, null, 0, 0, 0);
                        } catch (Exception e) {
                            sendToken(null, "auth_error");
                        }
                    } else {
                        sendToken(r.getAccessToken(), null);
                    }
                })
                .addOnFailureListener(e -> sendToken(null, "auth_error: " + e.getMessage()));
    }

    private void sendToken(String token, String err) {
        String js = "window.__memoToken&&window.__memoToken("
                + (token == null ? "null" : JSONObject.quote(token)) + ","
                + (err == null ? "null" : JSONObject.quote(err)) + ")";
        web.evaluateJavascript(js, null);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE) {
            Uri[] uris = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    uris = new Uri[n];
                    for (int i = 0; i < n; i++) uris[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    uris = new Uri[]{data.getData()};
                }
            }
            if (fileCb != null) fileCb.onReceiveValue(uris);
            fileCb = null;
        } else if (req == REQ_AUTH) {
            try {
                AuthorizationResult r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
                sendToken(r.getAccessToken(), r.getAccessToken() == null ? "denied" : null);
            } catch (Exception e) {
                sendToken(null, "canceled");
            }
        }
    }

    @Override
    public void onBackPressed() {
        // 편집 화면 → 목록 등은 웹 화면이 처리, 더 갈 곳이 없으면 앱 닫기
        web.evaluateJavascript("window.memoBack?String(window.memoBack()):'false'", v -> {
            if (!"\"true\"".equals(v) && !"true".equals(v)) finish();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 앱을 벗어날 때 쓰던 내용을 저장하고 드라이브에 올림
        if (web != null) web.evaluateJavascript("window.memoPause&&window.memoPause()", null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.evaluateJavascript("document.visibilityState==='visible'&&window.memoResume&&window.memoResume()", null);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }
}
