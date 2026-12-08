package org.gohezohservices.kwikparsel;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.Message;
import android.webkit.ValueCallback;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceError;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.window.OnBackInvokedDispatcher;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import com.google.firebase.messaging.FirebaseMessaging;

/** Trusted-site WebView. The native message bridge is available to the main frame only. */
public final class MainActivity extends Activity {
    private static final String HOME = "https://gohezoh-services.vercel.app";
    private static final int LOCATION_PERMISSION = 41;
    private static final int FILE_CHOOSER = 42;
    private static final int NOTIFICATION_PERMISSION = 43;
    private static final int CAMERA_PERMISSION = 44;
    private static final int ADMIN_NOTIFICATION_PERMISSION = 45;
    private static final int RIDE_NOTIFICATION_PERMISSION = 46;
    private static final int DOJAH_LOCATION_PERMISSION = 47;
    private WebView web;
    private FrameLayout splash;
    private ObjectAnimator splashAnimator;
    private String pendingTrackingToken;
    private String pendingPositionId;
    private ValueCallback<Uri[]> selectedFiles;
    private PermissionRequest pendingCameraRequest;
    private GeolocationPermissions.Callback pendingDojahLocationCallback;
    private String pendingDojahLocationOrigin;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        showBrandSplash(root);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                    if (web != null && web.canGoBack()) web.goBack();
                    else finish();
                });
        }
        AdminAlarmNotification.createChannel(this);
        RidePushNotification.createChannel(this);
        // Re-arm after a force-stop once the admin opens the app again.
        try { AdminAlarmScheduler.restoreAfterSystemEvent(this); }
        catch (RuntimeException ignored) { /* Opening the app must still work if Android delays alarms. */ }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            hideBrandSplash();
            web.loadData("<h2>Update Android System WebView</h2><p>This app needs a newer Android System WebView for secure phone tracking.</p>", "text/html", "UTF-8");
            return;
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageCommitVisible(WebView view, String url) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> hideBrandSplash(), 120);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) hideBrandSplash();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                if (allowed(request.getUrl())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); }
                catch (Exception ignored) { /* No external handler. */ }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    if (web == null || web.getUrl() == null || !allowed(Uri.parse(web.getUrl()))
                        || !cameraOriginAllowed(request.getOrigin())) { request.deny(); return; }
                    String[] resources = request.getResources();
                    boolean wantsCamera = false;
                    boolean wantsMicrophone = false;
                    for (String resource : resources) {
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) wantsCamera = true;
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) wantsMicrophone = true;
                    }
                    if (!wantsCamera && !wantsMicrophone) {
                        request.deny(); return;
                    }
                    boolean cameraGranted = !wantsCamera || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
                    boolean audioGranted = !wantsMicrophone || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
                    if (cameraGranted && audioGranted) {
                        grantRequestedMedia(request);
                    } else {
                        pendingCameraRequest = request;
                        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
                        if (!cameraGranted) missing.add(Manifest.permission.CAMERA);
                        if (!audioGranted) missing.add(Manifest.permission.RECORD_AUDIO);
                        requestPermissions(missing.toArray(new String[0]), CAMERA_PERMISSION);
                    }
                });
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                runOnUiThread(() -> {
                    Uri uri = Uri.parse(origin);
                    if (web == null || web.getUrl() == null || !allowed(Uri.parse(web.getUrl()))
                        || !cameraOriginAllowed(uri)) { callback.invoke(origin, false, false); return; }
                    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        callback.invoke(origin, true, false);
                    } else {
                        pendingDojahLocationCallback = callback;
                        pendingDojahLocationOrigin = origin;
                        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, DOJAH_LOCATION_PERMISSION);
                    }
                });
            }
            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (!isUserGesture) return false;
                WebView popup = new WebView(MainActivity.this);
                popup.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored, WebResourceRequest request) {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); }
                        catch (Exception error) { /* No external handler. */ }
                        popup.destroy();
                        return true;
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (selectedFiles != null) selectedFiles.onReceiveValue(null);
                selectedFiles = callback;
                try { startActivityForResult(params.createIntent(), FILE_CHOOSER); return true; }
                catch (Exception error) { selectedFiles = null; callback.onReceiveValue(null); return false; }
            }
        });
        WebViewCompat.addWebMessageListener(web, "KwikParselNative", Collections.singleton(HOME),
            (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                if (!isMainFrame || !allowed(sourceOrigin) || view.getUrl() == null || !allowed(Uri.parse(view.getUrl()))) return;
                runOnUiThread(() -> riderMessage(message.getData()));
            });
        WebViewCompat.addWebMessageListener(web, "GohezohLocation", Collections.singleton(HOME),
            (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                if (!isMainFrame || !allowed(sourceOrigin) || view.getUrl() == null || !allowed(Uri.parse(view.getUrl()))) return;
                runOnUiThread(() -> positionMessage(message.getData()));
            });
        web.loadUrl(initialUrl(getIntent()));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void showBrandSplash(FrameLayout root) {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        splash = new FrameLayout(this);
        splash.setBackgroundColor(Color.parseColor(dark ? "#101A19" : "#F4F6EF"));
        LinearLayout stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setGravity(Gravity.CENTER);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.mipmap.ic_launcher);
        stack.addView(mark, new LinearLayout.LayoutParams(dp(92), dp(92)));
        TextView name = new TextView(this);
        name.setText("KWIK-PARSEL");
        name.setTextSize(22);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setLetterSpacing(.12f);
        name.setTextColor(Color.parseColor(dark ? "#E9F2EA" : "#173B34"));
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(-2, -2);
        nameParams.topMargin = dp(20);
        stack.addView(name, nameParams);
        TextView byline = new TextView(this);
        byline.setText("BY GOHEZO INTEGRATED SERVICES");
        byline.setTextSize(10);
        byline.setLetterSpacing(.1f);
        byline.setTextColor(Color.parseColor(dark ? "#B2C3B7" : "#68786F"));
        stack.addView(byline, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout track = new FrameLayout(this);
        GradientDrawable trackShape = new GradientDrawable();
        trackShape.setColor(Color.parseColor(dark ? "#334C40" : "#D4DFC8"));
        trackShape.setCornerRadius(dp(6));
        track.setBackground(trackShape);
        track.setClipChildren(true);
        LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(dp(180), dp(5));
        trackParams.topMargin = dp(24);
        stack.addView(track, trackParams);
        View segment = new View(this);
        GradientDrawable segmentShape = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Color.parseColor("#87A746"), Color.parseColor("#D6EF72"), Color.parseColor("#173B34")});
        segmentShape.setCornerRadius(dp(6));
        segment.setBackground(segmentShape);
        track.addView(segment, new FrameLayout.LayoutParams(dp(72), dp(5)));
        splashAnimator = ObjectAnimator.ofFloat(segment, "translationX", -dp(72), dp(180));
        splashAnimator.setDuration(1250);
        splashAnimator.setRepeatCount(ValueAnimator.INFINITE);
        splashAnimator.setRepeatMode(ValueAnimator.REVERSE);
        splashAnimator.start();
        splash.addView(stack, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
    }

    private void hideBrandSplash() {
        if (splash == null) return;
        if (splashAnimator != null) splashAnimator.cancel();
        FrameLayout parent = (FrameLayout) splash.getParent();
        if (parent != null) parent.removeView(splash);
        splash = null;
    }

    private boolean allowed(Uri uri) {
        return uri != null && "https".equals(uri.getScheme()) && "gohezoh-services.vercel.app".equals(uri.getHost())
            && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private boolean cameraOriginAllowed(Uri uri) {
        if (uri == null || !"https".equals(uri.getScheme()) || (uri.getPort() != -1 && uri.getPort() != 443))
            return false;
        String host = uri.getHost();
        return "gohezoh-services.vercel.app".equals(host)
            || "widget.dojah.io".equals(host)
            || "identity.dojah.io".equals(host);
    }

    private void grantRequestedMedia(PermissionRequest request) {
        java.util.ArrayList<String> granted = new java.util.ArrayList<>();
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) granted.add(resource);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) granted.add(resource);
        }
        if (granted.isEmpty()) request.deny();
        else request.grant(granted.toArray(new String[0]));
    }

    private String initialUrl(Intent intent) {
        Uri uri = intent == null ? null : intent.getData();
        return allowed(uri) ? uri.toString() : HOME + "/";
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (web != null && allowed(intent.getData())) web.loadUrl(initialUrl(intent));
    }

    private void riderMessage(String data) {
        String requestedType = "";
        try {
            JSONObject message = new JSONObject(data);
            requestedType = message.optString("type");
            switch (requestedType) {
                case "verification:open": openRiderVerification(message); break;
                case "rider:status": sendRiderStatus(); break;
                case "admin:poll-status": adminPollStatus(); break;
                case "admin:enable-poll": enableAdminPoll(); break;
                case "admin:poll-registered": adminPollRegistered(); break;
                case "admin:disable-poll": disableAdminPoll(); break;
                case "admin:test-notification": testAdminNotification(); break;
                case "admin:open-notification-settings": openAdminNotificationSettings(); break;
                case "ride:status": sendRidePushStatus(); break;
                case "ride:register": enableRidePush(); break;
                case "ride:settings": openRideNotificationSettings(); break;
                case "ride:registered":
                    String rideUserId = message.optString("userId");
                    try { java.util.UUID.fromString(rideUserId); }
                    catch (Exception invalid) { break; }
                    getSharedPreferences("ride_push", MODE_PRIVATE).edit().putString("user_id", rideUserId).apply();
                    sendRidePushStatus();
                    break;
                case "ride:clear":
                    getSharedPreferences("ride_push", MODE_PRIVATE).edit().remove("user_id").apply();
                    stopService(new Intent(this, RiderRideAlarmService.class));
                    sendRidePushStatus();
                    break;
                case "ride:stop-alarm":
                    startService(new Intent(this, RiderRideAlarmService.class)
                        .setAction(RiderRideAlarmService.STOP).putExtra(RiderRideAlarmService.JOB_ID, message.optString("jobId")));
                    break;
                case "rider:background-settings":
                    showRiderLocationDisclosure(() -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
                    break;
                case "rider:set-duty":
                    if (RiderLocationService.active) startService(new Intent(this, RiderLocationService.class)
                        .setAction(RiderLocationService.ACTION_SET_DUTY)
                        .putExtra(RiderLocationService.EXTRA_DUTY, message.optBoolean("onDuty", false)));
                    new Handler(Looper.getMainLooper()).postDelayed(this::sendRiderStatus, 300);
                    break;
                case "rider:stop":
                    if (RiderLocationService.active) startService(new Intent(this, RiderLocationService.class).setAction(RiderLocationService.ACTION_STOP));
                    else sendRiderStatus();
                    new Handler(Looper.getMainLooper()).postDelayed(this::sendRiderStatus, 300);
                    break;
                case "rider:start":
                    String token = message.optString("trackingToken");
                    if (!token.matches("[0-9a-f]{64}")) { sendRiderEvent(false, "Phone tracking could not start"); return; }
                    pendingTrackingToken = token;
                    showRiderLocationDisclosure(() -> {
                        if (hasLocationPermission()) startTracking();
                        else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_PERMISSION);
                    });
                    break;
                default: break;
            }
        } catch (Exception error) {
            if (requestedType.startsWith("admin:"))
                sendAdminPollEvent("error", null, "Phone alerts could not be started.");
            else sendRiderEvent(false, "Phone tracking request was invalid");
        }
    }

    private void openRiderVerification(JSONObject message) {
        String widgetId = message.optString("widgetId");
        String referenceId = message.optString("referenceId");
        if (!widgetId.matches("[0-9a-f]{24}") || !referenceId.matches("KWP-RIDER-[0-9a-f-]{36}")) {
            sendVerificationOpenResult(false);
            return;
        }
        Uri url = Uri.parse("https://identity.dojah.io/").buildUpon()
            .appendQueryParameter("widget_id", widgetId)
            .appendQueryParameter("reference_id", referenceId).build();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE));
            sendVerificationOpenResult(true);
        } catch (Exception error) {
            sendVerificationOpenResult(false);
        }
    }

    private void sendVerificationOpenResult(boolean opened) {
        try { sendEvent("kwik-parsel:verification", new JSONObject().put("opened", opened)); }
        catch (Exception ignored) { /* The link remains available in the page. */ }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void sendRidePushStatus() {
        try {
            String registeredUser = getSharedPreferences("ride_push", MODE_PRIVATE).getString("user_id", "");
            sendEvent("kwik-parsel:ride-push", new JSONObject().put("type", "ride:status")
                .put("registeredUserId", registeredUser)
                .put("available", RidePushNotification.canPost(this))
                .put("audible", RidePushNotification.canRing(this)));
        } catch (Exception ignored) { /* Status can be requested again. */ }
    }

    private void enableRidePush() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, RIDE_NOTIFICATION_PERMISSION);
            return;
        }
        if (!RidePushNotification.canPost(this)) {
            sendRidePushStatus();
            return;
        }
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (!task.isSuccessful()) { sendRidePushStatus(); return; }
            try {
                String deviceId = getSharedPreferences("ride_push", MODE_PRIVATE).getString("device_id", null);
                if (deviceId == null) {
                    deviceId = java.util.UUID.randomUUID().toString();
                    getSharedPreferences("ride_push", MODE_PRIVATE).edit().putString("device_id", deviceId).apply();
                }
                sendEvent("kwik-parsel:ride-push", new JSONObject().put("type", "ride:token")
                    .put("deviceId", deviceId).put("fcmToken", task.getResult()));
            } catch (Exception ignored) { sendRidePushStatus(); }
        });
    }

    private void openRideNotificationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, RidePushNotification.CHANNEL));
        } catch (Exception error) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
        }
    }

    private void adminPollStatus() {
        AdminAlarmStore.Credential credential = AdminAlarmStore.read(this);
        if (!AdminAlarmNotification.canPost(this)) {
            sendAdminPollEvent("disabled", null, "Allow Android service notifications to hear alarms.");
        } else if (credential != null && credential.registered) {
            if (AdminAlarmNotification.hasSound(this))
                sendAdminPushState("enabled", null, "Phone service alarms are on.");
            else sendAdminPollEvent("error", null, "Service alarm sound is off in Android notification settings.");
        } else {
            sendAdminPollEvent("disabled", null, "Turn on phone service alarms in the Super Admin dashboard.");
        }
    }

    private void enableAdminPoll() {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ADMIN_NOTIFICATION_PERMISSION);
            return;
        }
        if (!AdminAlarmNotification.canPost(this)) {
            sendAdminPollEvent("disabled", null, "Enable service alarms in Android notification settings.");
            return;
        }
        if (!AdminAlarmNotification.hasSound(this)) {
            sendAdminPollEvent("error", null, "Turn on sound for Super Admin service alarms in Android notification settings.");
            return;
        }
        try {
            AdminAlarmStore.Credential credential = AdminAlarmStore.getOrCreate(this);
            sendAdminPollEvent("credentials", credential, "Registering this phone for service alarms.");
        } catch (Exception error) {
            sendAdminPollEvent("error", null, "Could not secure this phone's alarm credential.");
        }
    }

    private void adminPollRegistered() {
        if (!AdminAlarmNotification.canPost(this) || !AdminAlarmNotification.hasSound(this)
            || !AdminAlarmStore.markRegistered(this)) {
            sendAdminPollEvent("error", null, "Phone alarms could not start. Try again.");
            return;
        }
        AdminAlarmScheduler.enable(this);
        sendAdminPushState("enabled", null, "Phone service alarms are on.");
    }

    private void disableAdminPoll() {
        AdminAlarmStore.clear(this);
        AdminAlarmScheduler.disable(this);
        AdminAlarmPollWorker.clearDeliveryState(this);
        sendAdminPollEvent("disabled", null, "Phone service alarms are off on this device.");
    }

    private void testAdminNotification() {
        AdminAlarmStore.Credential credential = AdminAlarmStore.read(this);
        if (credential == null || !credential.registered || !AdminAlarmNotification.canPost(this)
            || !AdminAlarmNotification.hasSound(this)) {
            sendAdminPollEvent("error", null, "Enable phone service alarms before testing.");
            return;
        }
        if (!AdminAlarmScheduler.scheduleLockScreenTest(this)) {
            sendAdminPollEvent("error", null, "Android could not schedule the alarm test.");
            return;
        }
        sendAdminPollEvent("enabled", null, "Test alarm scheduled. Lock the phone now; Android may delay the alert.");
    }

    private void openAdminNotificationSettings() {
        try {
            Intent settings = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, AdminAlarmNotification.CHANNEL);
            startActivity(settings);
        } catch (Exception error) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
        }
    }

    private void sendAdminPollEvent(String status, AdminAlarmStore.Credential credential, String message) {
        try {
            JSONObject detail = new JSONObject().put("type", "admin:poll-state")
                .put("status", status).put("message", message);
            detail.put("lastPollAttemptAt", AdminAlarmPollWorker.lastPollAttemptAt(this));
            detail.put("lastServerCheckAt", AdminAlarmPollWorker.lastServerCheckAt(this));
            detail.put("lastPollOutcome", AdminAlarmPollWorker.lastPollOutcome(this));
            if (credential != null) {
                detail.put("deviceId", credential.deviceId);
                detail.put("deviceSecret", credential.secret);
            }
            sendEvent("kwik-parsel:admin-push", detail);
        } catch (Exception ignored) { /* The web screen can request state again. */ }
    }

    private void sendAdminPushState(String status, AdminAlarmStore.Credential credential, String message) {
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (!task.isSuccessful()) {
                sendAdminPollEvent("error", null, "Firebase phone alerts are unavailable.");
                return;
            }
            try {
                JSONObject detail = new JSONObject().put("type", "admin:poll-state")
                    .put("status", status).put("message", message)
                    .put("deviceId", AdminAlarmStore.read(this).deviceId)
                    .put("fcmToken", task.getResult());
                detail.put("lastPollAttemptAt", AdminAlarmPollWorker.lastPollAttemptAt(this));
                detail.put("lastServerCheckAt", AdminAlarmPollWorker.lastServerCheckAt(this));
                detail.put("lastPollOutcome", AdminAlarmPollWorker.lastPollOutcome(this));
                sendEvent("kwik-parsel:admin-push", detail);
            } catch (Exception ignored) { sendAdminPollEvent("error", null, "Phone alerts could not register."); }
        });
    }

    private void showRiderLocationDisclosure(Runnable continueAction) {
        if (getSharedPreferences("rider_location", MODE_PRIVATE).getBoolean("location_disclosure_v2", false)) {
            continueAction.run(); return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Rider location sharing")
            .setMessage("Kwik-Parsel collects location data to enable rider dispatch, customer delivery tracking, company vehicle and rider safety, and authorized location requests even when the app is closed or not in use. While on duty, location is updated automatically. While off duty, the app checks for authorized requests about once an hour and reports a fresh position only when requested. The rider can manage this permission in Android settings. Continue to the Android permission request?")
            .setNegativeButton("Not now", (dialog, which) -> { pendingTrackingToken = null; sendRiderEvent(false, "Location permission is needed for rider tracking"); })
            .setPositiveButton("Continue", (dialog, which) -> {
                getSharedPreferences("rider_location", MODE_PRIVATE).edit().putBoolean("location_disclosure_v2", true).apply();
                continueAction.run();
            })
            .setCancelable(false).show();
    }

    private void startTracking() {
        if (pendingTrackingToken == null) return;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
            return;
        }
        Intent intent = new Intent(this, RiderLocationService.class).setAction(RiderLocationService.ACTION_START)
            .putExtra(RiderLocationService.EXTRA_TOKEN, pendingTrackingToken);
        pendingTrackingToken = null;
        try { startForegroundService(intent); sendRiderEvent(true, "Connecting to phone GPS…"); }
        catch (Exception error) { sendRiderEvent(false, "Could not start phone GPS. Open the app and try again."); }
    }

    private void positionMessage(String data) {
        try {
            JSONObject message = new JSONObject(data);
            if ("position:settings".equals(message.optString("type"))) {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                return;
            }
            if (!"position:request".equals(message.optString("type"))) return;
            String id = message.optString("requestId");
            if (id.length() > 80 || id.isEmpty()) return;
            pendingPositionId = id;
            if (hasLocationPermission()) findPosition(id);
            else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_PERMISSION);
        } catch (Exception ignored) { /* Malformed web request. */ }
    }

    private void findPosition(String id) {
        LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean gps = manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean network = manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        if (!gps && !network) { sendPositionError(id, "unavailable"); return; }
        Location recent = null;
        try {
            if (gps && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                recent = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (network && hasLocationPermission()) {
                Location networkFix = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                if (recent == null || networkFix != null && networkFix.getAccuracy() < recent.getAccuracy()) recent = networkFix;
            }
        } catch (SecurityException ignored) { /* Ask for a fresh reading below. */ }
        if (recent != null && recent.hasAccuracy() && recent.getAccuracy() <= 100
            && Math.abs(System.currentTimeMillis() - recent.getTime()) <= 60000) {
            sendPosition(id, recent);
            return;
        }
        AtomicBoolean done = new AtomicBoolean(false);
        Handler handler = new Handler(Looper.getMainLooper());
        Location[] best = { null };
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location fix) {
                if (done.get() || !fix.hasAccuracy() || fix.getAccuracy() < 0 ||
                    Math.abs(System.currentTimeMillis() - fix.getTime()) > 60000) return;
                if (best[0] == null || fix.getAccuracy() < best[0].getAccuracy()) best[0] = fix;
                if (fix.getAccuracy() <= 100 && done.compareAndSet(false, true)) {
                    manager.removeUpdates(this);
                    sendPosition(id, fix);
                }
            }
            @Override public void onProviderDisabled(String provider) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        handler.postDelayed(() -> {
            if (done.compareAndSet(false, true)) {
                manager.removeUpdates(listener);
                if (best[0] == null) sendPositionError(id, "timeout");
                else sendPosition(id, best[0]);
            }
        }, 11000);
        try {
            if (gps && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper());
            if (network) manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0L, 0f, listener, Looper.getMainLooper());
        } catch (SecurityException error) {
            done.set(true); manager.removeUpdates(listener); sendPositionError(id, "permission_denied");
        } catch (IllegalArgumentException error) {
            done.set(true); manager.removeUpdates(listener); sendPositionError(id, "unavailable");
        }
    }

    private void sendPosition(String id, Location fix) {
        try {
            JSONObject result = new JSONObject();
            result.put("type", "gohezoh:position:result"); result.put("requestId", id);
            result.put("latitude", fix.getLatitude()); result.put("longitude", fix.getLongitude());
            result.put("accuracyMetres", (double) fix.getAccuracy()); result.put("capturedAt", fix.getTime());
            sendEvent("gohezoh:position", result);
        } catch (Exception error) { sendPositionError(id, "invalid"); }
    }

    private void sendPositionError(String id, String code) {
        try { sendEvent("gohezoh:position", new JSONObject().put("type", "gohezoh:position:result")
            .put("requestId", id).put("errorCode", code)); }
        catch (Exception ignored) { }
    }

    private void sendRiderStatus() { sendRiderEvent(RiderLocationService.active, RiderLocationService.status); }

    private void sendRiderEvent(boolean active, String message) {
        try { sendEvent("kwik-parsel:native", new JSONObject().put("type", "rider:status")
            .put("active", active).put("onDuty", RiderLocationService.onDuty).put("message", message)); }
        catch (Exception ignored) { }
    }

    private void sendEvent(String name, JSONObject detail) {
        if (web == null || web.getUrl() == null || !allowed(Uri.parse(web.getUrl()))) return;
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('" + name + "',{detail:" + detail.toString() + "}))", null);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION) {
            if (pendingCameraRequest != null) {
                grantRequestedMedia(pendingCameraRequest);
                pendingCameraRequest = null;
            }
            return;
        }
        if (requestCode == DOJAH_LOCATION_PERMISSION) {
            if (pendingDojahLocationCallback != null) {
                boolean granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                pendingDojahLocationCallback.invoke(pendingDojahLocationOrigin, granted, false);
                pendingDojahLocationCallback = null;
                pendingDojahLocationOrigin = null;
            }
            return;
        }
        if (requestCode == NOTIFICATION_PERMISSION) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) startTracking();
            else { pendingTrackingToken = null; sendRiderEvent(false, "Allow notifications to go online"); }
            return;
        }
        if (requestCode == ADMIN_NOTIFICATION_PERMISSION) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                enableAdminPoll();
            else sendAdminPollEvent("disabled", null, "Android notification permission was denied.");
            return;
        }
        if (requestCode == RIDE_NOTIFICATION_PERMISSION) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                enableRidePush();
            else sendRidePushStatus();
            return;
        }
        if (requestCode != LOCATION_PERMISSION) return;
        if (!hasLocationPermission()) {
            pendingTrackingToken = null;
            if (pendingPositionId != null) sendPositionError(pendingPositionId, "permission_denied");
            pendingPositionId = null;
            sendRiderEvent(false, "Allow phone location to go online");
            return;
        }
        if (pendingTrackingToken != null) startTracking();
        if (pendingPositionId != null) { findPosition(pendingPositionId); pendingPositionId = null; }
    }

    @Override protected void onResume() { super.onResume(); if (web != null) { sendRiderStatus(); sendRidePushStatus(); } }

    @SuppressLint("GestureBackNavigation") // API 33+ uses OnBackInvokedDispatcher above.
    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER && selectedFiles != null) {
            selectedFiles.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            selectedFiles = null;
        }
    }
}
