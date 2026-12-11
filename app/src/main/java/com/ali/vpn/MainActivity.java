package com.ali.vpn;

import android.app.Activity;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.content.Intent;
import android.content.Context;
import android.content.ServiceConnection;
import android.net.Uri;
import android.graphics.Color;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.JavascriptInterface;

import de.blinkt.openvpn.api.IOpenVPNAPIService;
import de.blinkt.openvpn.api.IOpenVPNStatusCallback;
import de.blinkt.openvpn.api.APIVpnProfile;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private WebView webView;
    private IOpenVPNAPIService vpnService;

    private boolean bound = false;
    private boolean apiReady = false;

    private String pendingConfig = null;

    private static final int API_PERMISSION = 7001;
    private static final int VPN_PERMISSION = 7002;
    private static final int FILE_PICKER = 7003;

    private final IOpenVPNStatusCallback statusCallback =
        new IOpenVPNStatusCallback.Stub() {
            @Override
            public void newStatus(
                String uuid,
                String state,
                String message,
                String level
            ) {
                runOnUiThread(() ->
                    setStatus("الحالة: " + state + " - " + message)
                );
            }
        };

    private final ServiceConnection connection =
        new ServiceConnection() {

            @Override
            public void onServiceConnected(
                android.content.ComponentName name,
                IBinder binder
            ) {
                vpnService =
                    IOpenVPNAPIService.Stub.asInterface(binder);

                requestApiPermission();
            }

            @Override
            public void onServiceDisconnected(
                android.content.ComponentName name
            ) {
                vpnService = null;
                apiReady = false;
                setStatus("انقطع الاتصال بخدمة OpenVPN");
            }
        };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().setStatusBarColor(Color.rgb(8,13,11));
        getWindow().setNavigationBarColor(Color.rgb(8,13,11));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(8,13,11));

        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);

        webView.addJavascriptInterface(
            new VpnBridge(),
            "AliVPN"
        );

        webView.setWebViewClient(new WebViewClient() {

            @Override
            public boolean shouldOverrideUrlLoading(
                WebView view,
                WebResourceRequest request
            ) {
                return openTelegram(
                    request.getUrl().toString()
                );
            }

            @Override
            public boolean shouldOverrideUrlLoading(
                WebView view,
                String url
            ) {
                return openTelegram(url);
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);

        bindOpenVPN();
    }

    private void bindOpenVPN() {
        Intent intent = new Intent(
            "de.blinkt.openvpn.api.IOpenVPNAPIService"
        );

        intent.setPackage("de.blinkt.openvpn");

        try {
            bound = bindService(
                intent,
                connection,
                Context.BIND_AUTO_CREATE
            );

            if (!bound) {
                setStatus("لم يتم العثور على تطبيق OpenVPN");
            } else {
                setStatus("جاري الاتصال بمحرك OpenVPN...");
            }

        } catch (Exception e) {
            setStatus("تعذر تشغيل خدمة OpenVPN");
        }
    }

    private void requestApiPermission() {
        try {
            Intent permission =
                vpnService.prepare(getPackageName());

            if (permission != null) {
                startActivityForResult(
                    permission,
                    API_PERMISSION
                );
            } else {
                requestVpnPermission();
            }

        } catch (Exception e) {
            setStatus("تعذر طلب صلاحية OpenVPN");
        }
    }

    private void requestVpnPermission() {
        try {
            Intent permission =
                vpnService.prepareVPNService();

            if (permission != null) {
                startActivityForResult(
                    permission,
                    VPN_PERMISSION
                );
            } else {
                finishPermissionSetup();
            }

        } catch (Exception e) {
            setStatus("تعذر طلب صلاحية VPN");
        }
    }

    private void finishPermissionSetup() {
        try {
            vpnService.registerStatusCallback(statusCallback);
            apiReady = true;

            setStatus("محرك OpenVPN جاهز لاختيار ملف الاتصال");

            connectPendingProfile();

        } catch (Exception e) {
            setStatus("تعذر تفعيل واجهة الاتصال");
        }
    }

    private void connectPendingProfile() {
        if (!apiReady || vpnService == null ||
            pendingConfig == null) {
            return;
        }

        try {
            APIVpnProfile profile =
                vpnService.addNewVPNProfile(
                    "Ali VPN Profile",
                    false,
                    pendingConfig
                );

            if (profile == null || profile.mUUID == null) {
                setStatus("تعذرت إضافة ملف VPN");
                return;
            }

            vpnService.startProfile(profile.mUUID);

            pendingConfig = null;

            setStatus("تم إرسال طلب تشغيل VPN إلى OpenVPN");

        } catch (Exception e) {
            setStatus("فشل تشغيل ملف VPN");
        }
    }

    private void chooseProfile() {
        Intent intent = new Intent(
            Intent.ACTION_OPEN_DOCUMENT
        );

        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");

        startActivityForResult(
            intent,
            FILE_PICKER
        );
    }

    private String getFileName(Uri uri) {
        String name = "VPN Profile";

        try (Cursor cursor = getContentResolver()
                .query(uri, null, null, null, null)) {

            if (cursor != null &&
                cursor.moveToFirst()) {

                int index = cursor.getColumnIndex(
                    OpenableColumns.DISPLAY_NAME
                );

                if (index >= 0) {
                    name = cursor.getString(index);
                }
            }

        } catch (Exception ignored) {}

        return name;
    }

    private void readProfile(Uri uri) {
        try {
            String fileName = getFileName(uri);

            if (!fileName.toLowerCase().endsWith(".ovpn")) {
                setStatus("اختر ملفاً بامتداد .ovpn");
                return;
            }

            String config;

            try (InputStream input =
                    getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream output =
                    new ByteArrayOutputStream()) {

                if (input == null) {
                    setStatus("تعذر قراءة الملف");
                    return;
                }

                byte[] buffer = new byte[4096];
                int count;

                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }

                config = output.toString("UTF-8");
            }

            if (!config.contains("client") ||
                !config.contains("remote ")) {
                setStatus("ملف OpenVPN غير صالح أو غير مكتمل");
                return;
            }

            pendingConfig = config;

            setStatus("تم اختيار الملف: " + fileName);

            if (apiReady) {
                connectPendingProfile();
            } else {
                setStatus("انتظر تجهيز صلاحيات OpenVPN");
            }

        } catch (Exception e) {
            setStatus("حدث خطأ أثناء قراءة ملف VPN");
        }
    }

    private void disconnectVpn() {
        try {
            if (vpnService != null && apiReady) {
                vpnService.disconnect();
                setStatus("تم إرسال طلب فصل VPN");
            } else {
                setStatus("خدمة OpenVPN غير جاهزة");
            }
        } catch (Exception e) {
            setStatus("تعذر فصل الاتصال");
        }
    }

    private void setStatus(String message) {
        if (webView == null) return;

        runOnUiThread(() -> {
            String safe = JSONObject.quote(message);

            webView.evaluateJavascript(
                "if(window.setVpnStatus){" +
                "window.setVpnStatus(" + safe + ");}",
                null
            );
        });
    }

    public class VpnBridge {

        @JavascriptInterface
        public void chooseProfile() {
            runOnUiThread(() -> {
                try {
                    MainActivity.this.chooseProfile();
                } catch (Exception e) {
                    setStatus("تعذر فتح اختيار الملفات");
                }
            });
        }

        @JavascriptInterface
        public void disconnectVpn() {
            runOnUiThread(() ->
                MainActivity.this.disconnectVpn()
            );
        }
    }

    private boolean openTelegram(String url) {
        if (url.startsWith("https://t.me/")) {
            try {
                Intent intent = new Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(url)
                );

                startActivity(intent);
                return true;

            } catch (Exception e) {
                return false;
            }
        }

        return false;
    }

    @Override
    protected void onActivityResult(
        int requestCode,
        int resultCode,
        Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == API_PERMISSION) {
            if (resultCode == RESULT_OK) {
                requestVpnPermission();
            } else {
                setStatus("لم تتم الموافقة على صلاحية OpenVPN");
            }
        }

        if (requestCode == VPN_PERMISSION) {
            if (resultCode == RESULT_OK) {
                finishPermissionSetup();
            } else {
                setStatus("لم تتم الموافقة على صلاحية VPN");
            }
        }

        if (requestCode == FILE_PICKER) {
            if (resultCode == RESULT_OK &&
                data != null &&
                data.getData() != null) {

                readProfile(data.getData());
            }
        }
    }

    @Override
    protected void onDestroy() {
        try {
            if (vpnService != null && apiReady) {
                vpnService.unregisterStatusCallback(
                    statusCallback
                );
            }
        } catch (Exception ignored) {}

        if (bound) {
            unbindService(connection);
            bound = false;
        }

        if (webView != null) {
            webView.destroy();
        }

        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
