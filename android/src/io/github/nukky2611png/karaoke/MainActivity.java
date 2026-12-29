package io.github.nukky2611png.karaoke;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Shows the karaoke web page as an app. The page is loaded from GitHub Pages, so
 * updating index.html there updates the app too; the APK rarely needs rebuilding.
 */
public class MainActivity extends Activity {
    private static final String HOST = "nukky2611-png.github.io";
    private static final String PATH = "/karaoke";
    private static final String HOME = "https://" + HOST + PATH + "/";
    private static final int REQ_MEDIA = 1, REQ_FILES = 2, REQ_STORAGE = 3;
    private static final int CHUNK = 4 * 131072; // base64 characters, a multiple of 4

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View errorView;
    private View fullView;
    private WebChromeClient.CustomViewCallback fullCallback;
    private PermissionRequest pendingMedia;
    private ValueCallback<Uri[]> fileCallback;
    private long lastBack;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(10, 9, 20));
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(10, 9, 20));
        root.addView(web, fill());
        errorView = buildErrorView();
        errorView.setVisibility(View.GONE);
        root.addView(errorView, fill());
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); // songs in a room start by themselves
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setAllowFileAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " KaraokeApp/1"); // the page hides its download button

        web.setWebViewClient(new PageClient());
        web.setWebChromeClient(new ChromeClient());
        web.setDownloadListener((url, agent, disposition, mime, length) -> {
            if (url.startsWith("blob:")) saveBlob(url);
            else openOutside(Uri.parse(url));
        });
        web.loadUrl(HOME);
    }

    private static FrameLayout.LayoutParams fill() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private View buildErrorView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.rgb(10, 9, 20));
        box.setClickable(true);
        TextView text = new TextView(this);
        text.setText(R.string.offline);
        text.setTextColor(Color.WHITE);
        text.setTextSize(18);
        text.setGravity(Gravity.CENTER);
        text.setPadding(48, 48, 48, 48);
        Button retry = new Button(this);
        retry.setText(R.string.retry);
        retry.setOnClickListener(v -> {
            errorView.setVisibility(View.GONE);
            web.loadUrl(HOME);
        });
        box.addView(text);
        box.addView(retry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private void toast(int message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void openOutside(Uri uri) {
        String scheme = uri.getScheme();
        if (!"https".equals(scheme) && !"http".equals(scheme)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_browser);
        }
    }

    private boolean has(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /* ---------- pages ---------- */
    private class PageClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false; // the YouTube player
            Uri u = request.getUrl();
            String path = u.getPath();
            if ("https".equals(u.getScheme()) && HOST.equals(u.getHost()) && path != null && path.startsWith(PATH)) return false;
            openOutside(u); // YouTube and other sites open in their own app
            return true;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) errorView.setVisibility(View.VISIBLE);
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            recreate(); // the page ran out of memory: start again instead of closing the app
            return true;
        }
    }

    /* ---------- microphone, camera, files, full screen ---------- */
    private class ChromeClient extends WebChromeClient {
        @Override
        public void onPermissionRequest(PermissionRequest request) {
            if (!HOST.equals(request.getOrigin().getHost())) {
                request.deny();
                return;
            }
            List<String> missing = new ArrayList<>();
            for (String r : request.getResources()) {
                String p = androidPermission(r);
                if (p != null && !has(p)) missing.add(p);
            }
            if (missing.isEmpty()) {
                answer(request);
                return;
            }
            if (pendingMedia != null) pendingMedia.deny();
            pendingMedia = request;
            requestPermissions(missing.toArray(new String[0]), REQ_MEDIA);
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            if (request == pendingMedia) pendingMedia = null;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*"); // songs, videos and .lrc lyrics
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
            try {
                startActivityForResult(i, REQ_FILES);
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (fullView != null) {
                callback.onCustomViewHidden();
                return;
            }
            fullView = view;
            fullCallback = callback;
            view.setBackgroundColor(Color.BLACK);
            root.addView(view, fill());
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            hideBars(true);
        }

        @Override
        public void onHideCustomView() {
            if (fullView == null) return;
            root.removeView(fullView);
            fullView = null;
            fullCallback = null;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            hideBars(false);
        }
    }

    private static String androidPermission(String resource) {
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) return Manifest.permission.RECORD_AUDIO;
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) return Manifest.permission.CAMERA;
        return null;
    }

    private void answer(PermissionRequest request) {
        List<String> ok = new ArrayList<>();
        for (String r : request.getResources()) {
            String p = androidPermission(r);
            if (p != null && has(p)) ok.add(r);
        }
        if (ok.isEmpty()) request.deny();
        else request.grant(ok.toArray(new String[0]));
    }

    private void hideBars(boolean hide) {
        getWindow().getDecorView().setSystemUiVisibility(!hide ? View.SYSTEM_UI_FLAG_VISIBLE
                : View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && fullView != null) hideBars(true);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        boolean granted = results.length > 0;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) granted = false;
        if (code == REQ_MEDIA) {
            if (!granted) toast(R.string.need_media);
            PermissionRequest request = pendingMedia;
            pendingMedia = null;
            if (request != null) answer(request);
        } else if (code == REQ_STORAGE) {
            toast(granted ? R.string.press_again : R.string.need_storage);
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_FILES || fileCallback == null) return;
        List<Uri> files = new ArrayList<>();
        if (result == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) files.add(clip.getItemAt(i).getUri());
            else if (data.getData() != null) files.add(data.getData());
        }
        fileCallback.onReceiveValue(files.isEmpty() ? null : files.toArray(new Uri[0]));
        fileCallback = null;
    }

    @Override
    public void onBackPressed() {
        if (fullView != null) {
            fullCallback.onCustomViewHidden(); // the page then leaves full screen
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBack < 2500) {
            finish();
            return;
        }
        lastBack = now; // one accidental tap must not close a room
        toast(R.string.back_again);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }

    /* ---------- save recordings ----------
       A recording only exists inside the page (blob:), so read it out piece by piece.
       No JavaScript interface is exposed, so the embedded player can't write files. */
    private interface Reply {
        void got(String value);
    }

    private void ask(String js, Reply reply) {
        web.evaluateJavascript(js, raw -> {
            String value = "";
            try {
                Object v = new JSONTokener(raw == null ? "null" : raw).nextValue();
                if (v instanceof String) value = (String) v;
            } catch (JSONException ignored) {
            }
            reply.got(value);
        });
    }

    private void saveBlob(String url) {
        if (Build.VERSION.SDK_INT < 29 && !has(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        web.evaluateJavascript("(function(){var u=" + JSONObject.quote(url) + ";"
                + "var a=[].slice.call(document.querySelectorAll('a[download]')).filter(function(x){return x.href===u})[0];"
                + "window.__dl={};"
                + "fetch(u).then(function(r){return r.blob()}).then(function(b){var f=new FileReader();"
                + "f.onload=function(){var s=String(f.result);window.__dl={n:(a&&a.download)||'karaoke.webm',d:s.slice(s.indexOf(',')+1)}};"
                + "f.readAsDataURL(b)}).catch(function(){window.__dl={e:1}})})()", null);
        waitForBlob(0);
    }

    private void waitForBlob(int tries) {
        ask("(function(){var d=window.__dl||{};return d.e?'!':d.d?JSON.stringify({n:d.n,l:d.d.length}):''})()", v -> {
            if (v.isEmpty() && tries < 150) {
                handler.postDelayed(() -> waitForBlob(tries + 1), 200);
                return;
            }
            try {
                JSONObject info = new JSONObject(v);
                Target t = new Target(info.getString("n"));
                copyBlob(t, 0, info.getInt("l"));
            } catch (JSONException | IOException e) {
                toast(R.string.save_failed);
            }
        });
    }

    private void copyBlob(Target t, int from, int total) {
        if (from >= total) {
            try {
                t.finish();
                toast(R.string.saved);
            } catch (IOException e) {
                t.abort();
                toast(R.string.save_failed);
            }
            web.evaluateJavascript("window.__dl=null", null);
            return;
        }
        ask("window.__dl.d.substr(" + from + "," + CHUNK + ")", part -> {
            try {
                if (part.isEmpty()) throw new IOException("no data");
                t.out.write(Base64.decode(part, Base64.DEFAULT));
            } catch (IOException | IllegalArgumentException e) {
                t.abort();
                toast(R.string.save_failed);
                return;
            }
            copyBlob(t, from + CHUNK, total);
        });
    }

    /** A new file in Download/Karaoke */
    private class Target {
        final OutputStream out;
        private Uri uri;
        private File file;

        Target(String wanted) throws IOException {
            String name = wanted.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]+", " ").trim();
            if (name.isEmpty()) name = "karaoke.webm";
            if (Build.VERSION.SDK_INT >= 29) {
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1));
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Karaoke");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("no file");
                out = getContentResolver().openOutputStream(uri);
                if (out == null) throw new IOException("no stream");
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Karaoke");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no folder");
                file = new File(dir, name);
                out = new FileOutputStream(file);
            }
        }

        void finish() throws IOException {
            out.close();
            if (uri != null) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, v, null, null);
            }
        }

        void abort() {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            if (uri != null) getContentResolver().delete(uri, null, null);
            else if (file != null) file.delete();
        }
    }
}
