package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * Web console fallback.
 *
 * <p>The everyday account/quota work now happens in {@link AdminActivity},
 * which is native. A few operations (audit log, bulk import) only exist in the
 * server's web console, so this screen stays as a thin, already-signed-in
 * WebView shell. The web UI keeps its session in localStorage, so the token the
 * app already holds is injected before the first render.</p>
 */
public final class AdminWebActivity extends Activity {

    private WebView web;
    private boolean injected;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Cloud.init(this);
        M3.Palette scheme = M3.of(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(scheme.surface);

        try {
            web = new WebView(this);
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setSupportZoom(false);
            settings.setBuiltInZoomControls(false);
            web.setBackgroundColor(scheme.surface);
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    if (injected) {
                        return;
                    }
                    injected = true;
                    String token = Cloud.token();
                    if (token != null && !token.isEmpty()) {
                        view.evaluateJavascript("localStorage.setItem('mc_token','"
                                + token + "');location.reload();", null);
                    }
                }
            });
            root.addView(web, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            // No WebView on this ROM: fall back to the system browser.
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Cloud.DEFAULT_SERVER)));
            } catch (Exception ignored) {
                // nothing else we can do
            }
            finish();
            return;
        }

        setContentView(root);
        web.loadUrl(Cloud.DEFAULT_SERVER);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
