package com.onebit.mobileserver;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final int REQ_FOLDER = 2001;
    private static final String PREFS = "mobile_server_prefs";

    private Uri selectedTreeUri;
    private String selectedFolderName = "";
    private boolean cfLoggedIn = false;

    private TextView folderTitle;
    private TextView folderSub;
    private View folderDot;
    private EditText portInput;
    private TextView cfLoginStatus;
    private TextView cfLoginBtn;
    private TextView actionBtn;
    private TextView statusText;
    private LinearLayout liveCard;
    private TextView liveUrlText;
    private TextView localUrlText;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean running = intent.getBooleanExtra(ServerService.EXTRA_RUNNING, false);
            String status = intent.getStringExtra(ServerService.EXTRA_STATUS);
            String localUrl = intent.getStringExtra(ServerService.EXTRA_LOCAL_URL);
            String publicUrl = intent.getStringExtra(ServerService.EXTRA_PUBLIC_URL);
            String error = intent.getStringExtra(ServerService.EXTRA_ERROR);
            updateUi(running, status, localUrl, publicUrl, error);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(Color.BLACK);
            w.setNavigationBarColor(Color.BLACK);
        }

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String savedUri = sp.getString("tree_uri", null);
        if (savedUri != null) {
            selectedTreeUri = Uri.parse(savedUri);
            selectedFolderName = sp.getString("folder_name", "Selected Folder");
        }
        String savedPort = sp.getString("port", "8080");
        cfLoggedIn = new File(getFilesDir(), ".cloudflared/cert.pem").exists();

        setContentView(buildMinimalistUi(savedPort));
        updateFolderDisplay();
        updateCfLoginDisplay();
        updateUi(
                ServerService.isRunning,
                ServerService.currentStatus,
                ServerService.currentLocalUrl,
                ServerService.currentPublicUrl,
                null
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(ServerService.BROADCAST_STATE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        updateUi(
                ServerService.isRunning,
                ServerService.currentStatus,
                ServerService.currentLocalUrl,
                ServerService.currentPublicUrl,
                null
        );
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
        }
    }

    private View buildMinimalistUi(String initialPort) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(20), dp(22), dp(20), dp(20));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(12));

        TextView brand = new TextView(this);
        brand.setText("MOBILE SERVER");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        brand.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(brand, brandLp);

        TextView tag = new TextView(this);
        tag.setText("CF TUNNEL");
        tag.setTextColor(Color.parseColor("#737373"));
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tag.setTypeface(Typeface.MONOSPACE);
        header.addView(tag);
        root.addView(header);

        View divider = new View(this);
        divider.setBackgroundColor(Color.parseColor("#1E1E1E"));
        root.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        // Main center column
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(body, bodyLp);

        // 01 / FOLDER CARD
        LinearLayout folderCard = makeCard();
        folderCard.setOnClickListener(v -> pickFolder());
        folderCard.addView(makeStepLabel("01 / FOLDER"));

        LinearLayout folderRow = new LinearLayout(this);
        folderRow.setOrientation(LinearLayout.HORIZONTAL);
        folderRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout folderMeta = new LinearLayout(this);
        folderMeta.setOrientation(LinearLayout.VERTICAL);
        folderTitle = new TextView(this);
        folderTitle.setText("Select Folder");
        folderTitle.setTextColor(Color.WHITE);
        folderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        folderTitle.setSingleLine(true);
        folderTitle.setEllipsize(TextUtils.TruncateAt.END);
        folderMeta.addView(folderTitle);

        folderSub = new TextView(this);
        folderSub.setText("Tap to choose directory to serve");
        folderSub.setTextColor(Color.parseColor("#737373"));
        folderSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        folderSub.setTypeface(Typeface.MONOSPACE);
        folderSub.setSingleLine(true);
        folderMeta.addView(folderSub);

        folderRow.addView(folderMeta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        folderDot = new View(this);
        folderDot.setBackground(makeCircle(Color.parseColor("#3A3A3A")));
        folderRow.addView(folderDot, new LinearLayout.LayoutParams(dp(9), dp(9)));
        folderCard.addView(folderRow);
        body.addView(folderCard, cardMargin(0));

        // 02 / PORT CARD
        LinearLayout portCard = makeCard();
        portCard.addView(makeStepLabel("02 / PORT"));
        portInput = new EditText(this);
        portInput.setText(initialPort);
        portInput.setHint("8080");
        portInput.setHintTextColor(Color.parseColor("#404040"));
        portInput.setTextColor(Color.WHITE);
        portInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        portInput.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        portInput.setBackgroundColor(Color.TRANSPARENT);
        portInput.setPadding(0, dp(2), 0, 0);
        portCard.addView(portInput);
        body.addView(portCard, cardMargin(12));

        // 03 / CLOUDFLARE LOGIN (REDIRECT LINK — NO TOKEN)
        LinearLayout cfCard = makeCard();
        LinearLayout cfTop = new LinearLayout(this);
        cfTop.setOrientation(LinearLayout.HORIZONTAL);
        cfTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout cfMeta = new LinearLayout(this);
        cfMeta.setOrientation(LinearLayout.VERTICAL);
        cfMeta.addView(makeStepLabel("03 / CLOUDFLARE TUNNEL"));
        cfLoginStatus = new TextView(this);
        cfLoginStatus.setTextColor(Color.parseColor("#A3A3A3"));
        cfLoginStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cfLoginStatus.setTypeface(Typeface.MONOSPACE);
        cfMeta.addView(cfLoginStatus);
        cfTop.addView(cfMeta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        cfLoginBtn = new TextView(this);
        cfLoginBtn.setText("CF LOGIN");
        cfLoginBtn.setTextColor(Color.WHITE);
        cfLoginBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        cfLoginBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        cfLoginBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        cfLoginBtn.setBackground(makeRoundedRect(Color.parseColor("#141414"), Color.parseColor("#333333"), dp(8)));
        cfLoginBtn.setOnClickListener(v -> startCloudflareRedirectLogin());
        cfTop.addView(cfLoginBtn);
        cfCard.addView(cfTop);
        body.addView(cfCard, cardMargin(12));

        // LIVE URL CARD (visible when running)
        liveCard = makeCard();
        liveCard.setVisibility(View.GONE);
        liveCard.addView(makeStepLabel("LIVE ENDPOINT (TAP TO COPY)"));

        liveUrlText = new TextView(this);
        liveUrlText.setTextColor(Color.parseColor("#22C55E"));
        liveUrlText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        liveUrlText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        liveUrlText.setSingleLine(true);
        liveUrlText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        liveUrlText.setOnClickListener(v -> copyText(liveUrlText.getText().toString()));
        liveCard.addView(liveUrlText);

        localUrlText = new TextView(this);
        localUrlText.setTextColor(Color.parseColor("#737373"));
        localUrlText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        localUrlText.setTypeface(Typeface.MONOSPACE);
        localUrlText.setPadding(0, dp(4), 0, 0);
        liveCard.addView(localUrlText);

        LinearLayout liveActions = new LinearLayout(this);
        liveActions.setOrientation(LinearLayout.HORIZONTAL);
        liveActions.setPadding(0, dp(10), 0, 0);

        TextView copyBtn = makeSmallButton("COPY URL");
        copyBtn.setOnClickListener(v -> copyText(liveUrlText.getText().toString()));
        TextView openBtn = makeSmallButton("OPEN");
        openBtn.setOnClickListener(v -> openUrl(liveUrlText.getText().toString()));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        half.rightMargin = dp(8);
        liveActions.addView(copyBtn, half);
        liveActions.addView(openBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        liveCard.addView(liveActions);
        body.addView(liveCard, cardMargin(12));

        // STATUS LINE
        statusText = new TextView(this);
        statusText.setTextColor(Color.parseColor("#737373"));
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusText.setTypeface(Typeface.MONOSPACE);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, dp(12), 0, dp(10));
        body.addView(statusText);

        // PRIMARY START / STOP BUTTON
        actionBtn = new TextView(this);
        actionBtn.setText("GO LIVE");
        actionBtn.setTextColor(Color.BLACK);
        actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        actionBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        actionBtn.setGravity(Gravity.CENTER);
        actionBtn.setBackground(makeRoundedRect(Color.WHITE, Color.WHITE, dp(14)));
        actionBtn.setOnClickListener(v -> toggleServer());
        body.addView(actionBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        // Footer
        TextView footer = new TextView(this);
        footer.setText("LOCAL FOLDER → CLOUDFLARE TUNNEL");
        footer.setTextColor(Color.parseColor("#404040"));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        footer.setTypeface(Typeface.MONOSPACE);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer);

        return root;
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQ_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            selectedTreeUri = uri;
            String last = uri.getLastPathSegment();
            selectedFolderName = (last != null && last.contains(":")) ? last.substring(last.indexOf(':') + 1) : (last != null ? last : "Selected Folder");
            if (selectedFolderName.isEmpty()) selectedFolderName = "Root Storage";

            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("tree_uri", uri.toString())
                    .putString("folder_name", selectedFolderName)
                    .apply();
            updateFolderDisplay();
        }
    }

    private void startCloudflareRedirectLogin() {
        statusText.setText("Opening Cloudflare login...");
        new Thread(() -> {
            try {
                String[] session = TunnelManager.createBrowserLoginSession();
                String loginUrl = session[0];
                String transferUrl = session[1];
                runOnUiThread(() -> {
                    openUrl(loginUrl);
                    statusText.setText("Approve login in browser...");
                });
                String certPem = TunnelManager.pollBrowserLoginCert(transferUrl, 120);
                if (certPem != null) {
                    File cfDir = new File(getFilesDir(), ".cloudflared");
                    if (!cfDir.exists()) cfDir.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(new File(cfDir, "cert.pem"))) {
                        fos.write(certPem.getBytes(StandardCharsets.UTF_8));
                    }
                    cfLoggedIn = true;
                    runOnUiThread(() -> {
                        updateCfLoginDisplay();
                        statusText.setText("Cloudflare account linked");
                    });
                } else {
                    runOnUiThread(() -> statusText.setText("Browser login timed out (Quick Tunnel still works)"));
                }
            } catch (Exception e) {
                runOnUiThread(() -> statusText.setText("Login error: " + e.getMessage()));
            }
        }).start();
    }

    private void toggleServer() {
        if (ServerService.isRunning) {
            Intent stop = new Intent(this, ServerService.class);
            stop.setAction(ServerService.ACTION_STOP);
            startService(stop);
            return;
        }
        if (selectedTreeUri == null) {
            Toast.makeText(this, "Select a folder first", Toast.LENGTH_SHORT).show();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
            if (port < 1024 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            Toast.makeText(this, "Enter port between 1024 and 65535", Toast.LENGTH_SHORT).show();
            return;
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("port", String.valueOf(port)).apply();

        Intent start = new Intent(this, ServerService.class);
        start.setAction(ServerService.ACTION_START);
        start.putExtra(ServerService.EXTRA_TREE_URI, selectedTreeUri.toString());
        start.putExtra(ServerService.EXTRA_PORT, port);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(start);
        } else {
            startService(start);
        }
    }

    private void updateFolderDisplay() {
        if (selectedTreeUri != null) {
            folderTitle.setText(selectedFolderName);
            folderSub.setText("Ready to serve");
            folderDot.setBackground(makeCircle(Color.parseColor("#22C55E")));
        } else {
            folderTitle.setText("Select Folder");
            folderSub.setText("Tap to choose directory to serve");
            folderDot.setBackground(makeCircle(Color.parseColor("#3A3A3A")));
        }
    }

    private void updateCfLoginDisplay() {
        if (cfLoggedIn) {
            cfLoginStatus.setText("Authorized · Instant Tunnel ready");
            cfLoginBtn.setText("RELINK");
        } else {
            cfLoginStatus.setText("No token needed · Quick / Redirect");
            cfLoginBtn.setText("CF LOGIN");
        }
    }

    private void updateUi(boolean running, String status, String localUrl, String publicUrl, String error) {
        if (running) {
            actionBtn.setText("STOP SERVER");
            actionBtn.setTextColor(Color.WHITE);
            actionBtn.setBackground(makeRoundedRect(Color.parseColor("#1F1F1F"), Color.parseColor("#EF4444"), dp(14)));
            portInput.setEnabled(false);
            liveCard.setVisibility(View.VISIBLE);
            localUrlText.setText("Local: " + (localUrl != null ? localUrl : ""));
            if (publicUrl != null && !publicUrl.isEmpty()) {
                liveUrlText.setText(publicUrl);
                liveUrlText.setTextColor(Color.parseColor("#22C55E"));
            } else {
                liveUrlText.setText("Connecting Cloudflare Tunnel...");
                liveUrlText.setTextColor(Color.parseColor("#EAB308"));
            }
        } else {
            actionBtn.setText("GO LIVE");
            actionBtn.setTextColor(Color.BLACK);
            actionBtn.setBackground(makeRoundedRect(Color.WHITE, Color.WHITE, dp(14)));
            portInput.setEnabled(true);
            liveCard.setVisibility(View.GONE);
        }
        if (error != null && !error.isEmpty()) {
            statusText.setText(error);
            statusText.setTextColor(Color.parseColor("#EF4444"));
        } else {
            statusText.setText(status != null && !status.isEmpty() ? status : "Ready");
            statusText.setTextColor(Color.parseColor("#737373"));
        }
    }

    private void copyText(String text) {
        if (text == null || !text.startsWith("http")) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Mobile Server URL", text));
            Toast.makeText(this, "Copied URL", Toast.LENGTH_SHORT).show();
        }
    }

    private void openUrl(String url) {
        if (url == null || !url.startsWith("http")) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(makeRoundedRect(Color.parseColor("#0A0A0A"), Color.parseColor("#1E1E1E"), dp(14)));
        return card;
    }

    private TextView makeStepLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#737373"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private TextView makeSmallButton(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(9), dp(10), dp(9));
        tv.setBackground(makeRoundedRect(Color.parseColor("#141414"), Color.parseColor("#2A2A2A"), dp(8)));
        return tv;
    }

    private LinearLayout.LayoutParams cardMargin(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private GradientDrawable makeRoundedRect(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(radius);
        return d;
    }

    private GradientDrawable makeCircle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
