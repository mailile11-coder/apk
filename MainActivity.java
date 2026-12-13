package com.example.simplelauncher;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.provider.Settings;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final String ASSET_URL = "file:///android_asset/webos.html";

    private final List<ResolveInfo> apps = new ArrayList<>();
    private BaseAdapter adapter;
    private PackageManager pm;
    private SharedPreferences prefs;
    private WebView web;
    private final String token = UUID.randomUUID().toString();

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (adapter != null) loadApps(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pm = getPackageManager();
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packageReceiver, f);

        setMode(prefs.getBoolean("webos", true));
    }

    /** true = WebOS mode, false = classic grid */
    private void setMode(boolean webos) {
        prefs.edit().putBoolean("webos", webos).apply();
        if (web != null) { web.destroy(); web = null; }
        adapter = null;
        if (webos) buildWebOS(); else buildClassic();
    }

    // ---------------------------------------------------------------- WebOS mode

    private void buildWebOS() {
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xFF0F1220);

        web = new WebView(this);
        web.setBackgroundColor(0xFF0F1220);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);

        web.addJavascriptInterface(new Bridge(), "Android");

        web.setWebViewClient(new WebViewClient() {
            private boolean intercept(String url) {
                if (url != null && url.startsWith("file:///android_asset/")) return false;
                openExternal(url);
                return true;
            }
            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return intercept(url); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return r.isForMainFrame() && intercept(r.getUrl().toString());
            }
            @Override public void onPageFinished(WebView v, String url) {
                // Only the local page gets the token; sites inside iframes can't read it
                if (url != null && url.startsWith("file:///android_asset/"))
                    v.evaluateJavascript("window.__tok='" + token + "'", null);
            }
        });

        // window.open / target=_blank from the page -> system browser
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message resultMsg) {
                WebView tmp = new WebView(MainActivity.this);
                tmp.setWebViewClient(new WebViewClient() {
                    @SuppressWarnings("deprecation")
                    @Override public boolean shouldOverrideUrlLoading(WebView w, String url) {
                        openExternal(url); w.destroy(); return true;
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
                        openExternal(r.getUrl().toString()); w.destroy(); return true;
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(tmp);
                resultMsg.sendToTarget();
                return true;
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        web.loadUrl(ASSET_URL);
    }

    private void openExternal(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) { }
    }

    /** What the WebOS page can call. Every call must carry the session token. */
    private class Bridge {
        private boolean ok(String t) { return token.equals(t); }

        @JavascriptInterface
        public String apps(String t) {
            JSONArray arr = new JSONArray();
            if (!ok(t)) return arr.toString();
            try {
                for (ResolveInfo ri : queryLaunchables()) {
                    JSONObject o = new JSONObject();
                    o.put("l", String.valueOf(ri.loadLabel(pm)));
                    o.put("p", ri.activityInfo.packageName);
                    arr.put(o);
                }
            } catch (Exception ignored) { }
            return arr.toString();
        }

        @JavascriptInterface
        public String icon(String t, String pkg) {
            if (!ok(t)) return "";
            try {
                Drawable d = pm.getApplicationIcon(pkg);
                Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, 96, 96);
                d.draw(c);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
                return "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void launch(final String t, final String pkg) {
            if (!ok(t)) return;
            runOnUiThread(new Runnable() { public void run() {
                Intent i = pm.getLaunchIntentForPackage(pkg);
                if (i != null) startActivity(i);
            }});
        }

        @JavascriptInterface
        public void classic(String t) {
            if (!ok(t)) return;
            runOnUiThread(new Runnable() { public void run() { setMode(false); }});
        }
    }

    // ------------------------------------------------------------- Classic mode

    private void buildClassic() {
        FrameLayout root = new FrameLayout(this);

        GridView grid = new GridView(this);
        grid.setNumColumns(4);
        int pad = dp(12);
        grid.setPadding(pad, dp(32), pad, dp(72));
        grid.setClipToPadding(false);
        grid.setVerticalSpacing(dp(16));
        grid.setSelector(android.R.color.transparent);

        adapter = new AppAdapter();
        grid.setAdapter(adapter);

        grid.setOnItemClickListener((p, v, pos, id) -> {
            Intent launch = pm.getLaunchIntentForPackage(apps.get(pos).activityInfo.packageName);
            if (launch != null) startActivity(launch);
        });
        // Long press: app info (uninstall from there)
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + apps.get(pos).activityInfo.packageName)));
            return true;
        });
        root.addView(grid);

        TextView sw = new TextView(this);
        sw.setText("WebOS mode");
        sw.setTextColor(Color.WHITE);
        sw.setTextSize(13);
        sw.setPadding(dp(16), dp(10), dp(16), dp(10));
        sw.setBackgroundColor(0xCC1B2036);
        sw.setOnClickListener(v -> setMode(true));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(16);
        root.addView(sw, lp);

        setContentView(root);
        loadApps();
    }

    private List<ResolveInfo> queryLaunchables() {
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> found = pm.queryIntentActivities(main, 0);
        Collections.sort(found, new ResolveInfo.DisplayNameComparator(pm));
        List<ResolveInfo> out = new ArrayList<>();
        for (ResolveInfo ri : found)
            if (!ri.activityInfo.packageName.equals(getPackageName())) out.add(ri);
        return out;
    }

    private void loadApps() {
        apps.clear();
        apps.addAll(queryLaunchables());
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override public void onBackPressed() { /* a launcher shouldn't close on Back */ }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packageReceiver);
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return apps.size(); }
        @Override public Object getItem(int p) { return apps.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            LinearLayout row;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setGravity(Gravity.CENTER_HORIZONTAL);
                row.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                ImageView icon = new ImageView(MainActivity.this);
                icon.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(52)));
                row.addView(icon);
                TextView label = new TextView(MainActivity.this);
                label.setTextColor(Color.WHITE);
                label.setTextSize(12);
                label.setMaxLines(1);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                label.setGravity(Gravity.CENTER);
                label.setShadowLayer(4, 0, 1, Color.BLACK);
                row.addView(label);
            } else row = (LinearLayout) convert;
            ResolveInfo ri = apps.get(pos);
            ((ImageView) row.getChildAt(0)).setImageDrawable(ri.loadIcon(pm));
            ((TextView) row.getChildAt(1)).setText(ri.loadLabel(pm));
            return row;
        }
    }
}
