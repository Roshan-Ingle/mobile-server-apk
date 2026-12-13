package com.onebit.mobileserver;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int REQ_FOLDER = 3001;
    private static final int REQ_NOTIF = 3002;

    // Material 3 Dark Tonal Palette
    private static final int M3_BG = Color.parseColor("#0F1115");
    private static final int M3_SURFACE = Color.parseColor("#181B22");
    private static final int M3_SURFACE_HIGH = Color.parseColor("#222631");
    private static final int M3_OUTLINE = Color.parseColor("#2E3442");
    private static final int M3_PRIMARY = Color.parseColor("#A8C7FA");
    private static final int M3_ON_PRIMARY = Color.parseColor("#062E6F");
    private static final int M3_PRIMARY_CONTAINER = Color.parseColor("#0842A0");
    private static final int M3_ON_SURFACE = Color.parseColor("#E3E6EC");
    private static final int M3_MUTED = Color.parseColor("#9AA0AE");
    private static final int M3_GREEN_BG = Color.parseColor("#0F3520");
    private static final int M3_GREEN_FG = Color.parseColor("#7CE0A0");
    private static final int M3_ERR_FG = Color.parseColor("#F2B8B5");

    private List<SiteConfig> sites;
    private LinearLayout listContainer;
    private TextView cfChip;
    private TextView batteryChip;

    private Uri pendingTreeUri;
    private String pendingFolderName = "";
    private TextView pendingFolderLabel;
    private final AtomicBoolean cfLoginInProgress = new AtomicBoolean(false);

    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            renderSites();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(M3_BG);
            w.setNavigationBarColor(M3_BG);
        }

        sites = SiteConfig.loadAll(this);
        setContentView(buildRootView());
        requestNotificationPermissionIfNeeded();
        refreshTopChips();
        renderSites();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(ServerService.BROADCAST_UPDATE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(updateReceiver, filter);
        }
        refreshTopChips();
        renderSites();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(updateReceiver);
        } catch (Exception ignored) {
        }
    }

    private View buildRootView() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(M3_BG);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);

        LinearLayout appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.VERTICAL);
        appBar.setPadding(dp(20), dp(22), dp(20), dp(14));

        TextView title = new TextView(this);
        title.setText("Mobile Server");
        title.setTextColor(M3_ON_SURFACE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        appBar.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Static & Node.js · Multi-Tunnel · Low-Power 24/7");
        sub.setTextColor(M3_MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(3), 0, dp(14));
        appBar.addView(sub);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);

        cfChip = makePillChip("CF Login", M3_SURFACE_HIGH, M3_ON_SURFACE);
        cfChip.setOnClickListener(v -> startCloudflareRedirectLogin());
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c1.rightMargin = dp(10);
        chips.addView(cfChip, c1);

        batteryChip = makePillChip("24/7 Mode", M3_SURFACE_HIGH, M3_ON_SURFACE);
        batteryChip.setOnClickListener(v -> requestBatteryExemption());
        chips.addView(batteryChip);

        appBar.addView(chips);
        main.addView(appBar);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(16), dp(4), dp(16), dp(96));
        scroll.addView(listContainer);
        main.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        frame.addView(main, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView fab = new TextView(this);
        fab.setText("+  Add Site");
        fab.setTextColor(M3_ON_PRIMARY);
        fab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        fab.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        fab.setPadding(dp(22), dp(15), dp(22), dp(15));
        fab.setBackground(makeRounded(M3_PRIMARY, M3_PRIMARY, dp(18)));
        fab.setElevation(dp(6));
        fab.setOnClickListener(v -> openAddSiteDialog());

        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.rightMargin = dp(20);
        fabLp.bottomMargin = dp(24);
        frame.addView(fab, fabLp);

        // Android 15+ Edge-to-Edge WindowInsets handling
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset;
            int bottomInset;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                topInset = bars.top;
                bottomInset = bars.bottom;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
            }
            appBar.setPadding(dp(20), dp(22) + topInset, dp(20), dp(14));
            listContainer.setPadding(dp(16), dp(4), dp(16), dp(96) + bottomInset);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) fab.getLayoutParams();
            lp.bottomMargin = dp(24) + bottomInset;
            fab.setLayoutParams(lp);
            return insets;
        });

        return frame;
    }

    private void refreshTopChips() {
        boolean linked = TunnelManager.loadCertInfo(this) != null;
        if (linked) {
            cfChip.setText("CF Linked ✓");
            cfChip.setBackground(makeRounded(M3_GREEN_BG, M3_GREEN_BG, dp(100)));
            cfChip.setTextColor(M3_GREEN_FG);
        } else {
            cfChip.setText("CF Login");
            cfChip.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(100)));
            cfChip.setTextColor(M3_ON_SURFACE);
        }

        boolean ignoringBattery = isIgnoringBatteryOptimizations();
        if (ignoringBattery) {
            batteryChip.setText("24/7 Active ✓");
            batteryChip.setBackground(makeRounded(M3_GREEN_BG, M3_GREEN_BG, dp(100)));
            batteryChip.setTextColor(M3_GREEN_FG);
        } else {
            batteryChip.setText("Enable 24/7");
            batteryChip.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(100)));
            batteryChip.setTextColor(M3_PRIMARY);
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (isIgnoringBatteryOptimizations()) {
                Toast.makeText(this, "24/7 background mode is already enabled", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "Open App Info > Battery > Unrestricted", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void renderSites() {
        listContainer.removeAllViews();
        if (sites.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(64), dp(24), dp(24));

            TextView t = new TextView(this);
            t.setText("No sites yet");
            t.setTextColor(M3_ON_SURFACE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            t.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            empty.addView(t);

            TextView s = new TextView(this);
            s.setText("Tap + Add Site to host a Static folder or Node.js app on any port with a Cloudflare Tunnel or Custom Domain.");
            s.setTextColor(M3_MUTED);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            s.setGravity(Gravity.CENTER);
            s.setPadding(0, dp(8), 0, 0);
            empty.addView(s);
            listContainer.addView(empty);
            return;
        }

        for (SiteConfig site : sites) {
            listContainer.addView(buildSiteCard(site));
        }
    }

    private View buildSiteCard(SiteConfig site) {
        ServerService.SiteRuntime rt = ServerService.RUNTIMES.get(site.id);
        boolean isRunning = rt != null && rt.running;
        String publicUrl = (rt != null && rt.publicUrl != null) ? rt.publicUrl : "";
        String status = (rt != null && rt.status != null) ? rt.status : "Stopped";
        String err = (rt != null && rt.error != null) ? rt.error : "";

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        card.setBackground(makeRounded(M3_SURFACE, isRunning ? M3_PRIMARY_CONTAINER : M3_OUTLINE, dp(22)));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(12);
        card.setLayoutParams(cardLp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(site.name);
        nameTv.setTextColor(M3_ON_SURFACE);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        nameTv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        nameRow.addView(nameTv);

        boolean isNode = SiteConfig.MODE_NODE.equals(site.mode);
        TextView badge = makeSmallBadge(isNode ? "NODE.JS" : "STATIC", isNode ? Color.parseColor("#1B3124") : M3_SURFACE_HIGH, isNode ? M3_GREEN_FG : M3_PRIMARY);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(8);
        nameRow.addView(badge, bLp);
        titleCol.addView(nameRow);

        String domainLabel = (site.customDomain != null && !site.customDomain.isEmpty()) ? site.customDomain : "Quick Tunnel";
        TextView meta = new TextView(this);
        meta.setText(site.folderName + "  ·  :" + site.port + "  ·  " + domainLabel);
        meta.setTextColor(M3_MUTED);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(0, dp(3), 0, 0);
        titleCol.addView(meta);

        top.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(this);
        toggle.setChecked(isRunning);
        toggle.setOnCheckedChangeListener((btn, checked) -> {
            site.autoStart = checked;
            SiteConfig.saveAll(this, sites);
            Intent i = new Intent(this, ServerService.class);
            i.setAction(checked ? ServerService.ACTION_START_SITE : ServerService.ACTION_STOP_SITE);
            i.putExtra(ServerService.EXTRA_SITE_ID, site.id);
            try {
                if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(i);
                } else {
                    startService(i);
                }
            } catch (Exception e) {
                Toast.makeText(this, "Could not update service: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        top.addView(toggle);
        card.addView(top);

        if (isRunning || !err.isEmpty()) {
            TextView urlTv = new TextView(this);
            urlTv.setPadding(dp(12), dp(9), dp(12), dp(9));
            urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            urlTv.setTypeface(Typeface.MONOSPACE);
            urlTv.setSingleLine(true);
            urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            uLp.topMargin = dp(12);

            if (!publicUrl.isEmpty()) {
                urlTv.setText(publicUrl);
                urlTv.setTextColor(M3_GREEN_FG);
                urlTv.setBackground(makeRounded(M3_GREEN_BG, M3_GREEN_BG, dp(12)));
                urlTv.setOnClickListener(v -> copyText(publicUrl));
            } else if (!err.isEmpty()) {
                urlTv.setText(err);
                urlTv.setTextColor(M3_ERR_FG);
                urlTv.setBackground(makeRounded(Color.parseColor("#35191A"), Color.parseColor("#5C2B2D"), dp(12)));
            } else {
                urlTv.setText(status);
                urlTv.setTextColor(M3_PRIMARY);
                urlTv.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(12)));
            }
            card.addView(urlTv, uLp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(12), 0, 0);

        if (!publicUrl.isEmpty()) {
            TextView copyBtn = makeCardBtn("Copy");
            copyBtn.setOnClickListener(v -> copyText(publicUrl));
            actions.addView(copyBtn, btnMargin());

            TextView openBtn = makeCardBtn("Open");
            openBtn.setOnClickListener(v -> openUrl(publicUrl));
            actions.addView(openBtn, btnMargin());
        }

        TextView logsBtn = makeCardBtn("Logs");
        logsBtn.setOnClickListener(v -> showLogsDialog(site));
        actions.addView(logsBtn, btnMargin());

        TextView delBtn = makeCardBtn("Delete");
        delBtn.setTextColor(M3_ERR_FG);
        delBtn.setOnClickListener(v -> confirmDeleteSite(site, isRunning));
        actions.addView(delBtn);
        card.addView(actions);

        return card;
    }

    private void confirmDeleteSite(SiteConfig site, boolean isRunning) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Delete " + site.name + "?")
                .setMessage("This stops the site and removes its local config and cached files.")
                .setPositiveButton("Delete", (d, w) -> {
                    sites.remove(site);
                    SiteConfig.saveAll(this, sites);
                    if (isRunning) {
                        Intent del = new Intent(this, ServerService.class);
                        del.setAction(ServerService.ACTION_DELETE_SITE);
                        del.putExtra(ServerService.EXTRA_SITE_ID, site.id);
                        try {
                            startService(del);
                        } catch (Exception ignored) {
                            ServerService.RUNTIMES.remove(site.id);
                            NodeRunner.cleanupSiteDir(this, site.id);
                            TunnelManager.cleanupSiteMeta(this, site.id);
                        }
                    } else {
                        ServerService.RUNTIMES.remove(site.id);
                        NodeRunner.cleanupSiteDir(this, site.id);
                        TunnelManager.cleanupSiteMeta(this, site.id);
                    }
                    renderSites();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openAddSiteDialog() {
        pendingTreeUri = null;
        pendingFolderName = "";

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(6));
        box.setBackgroundColor(M3_SURFACE);

        EditText nameIn = makeDialogInput("Site Name (e.g. Portfolio)", "");
        box.addView(nameIn, dialogMargin());

        final String[] selectedMode = new String[]{SiteConfig.MODE_STATIC};
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView staticBtn = makePillChip("Static Folder", M3_PRIMARY_CONTAINER, M3_PRIMARY);
        TextView nodeBtn = makePillChip("Node.js App", M3_SURFACE_HIGH, M3_MUTED);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mLp.rightMargin = dp(8);
        staticBtn.setGravity(Gravity.CENTER);
        nodeBtn.setGravity(Gravity.CENTER);
        modeRow.addView(staticBtn, mLp);
        modeRow.addView(nodeBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(modeRow, dialogMargin());

        EditText entryIn = makeDialogInput("Node Entry File (e.g. index.js)", "index.js");
        entryIn.setVisibility(View.GONE);
        box.addView(entryIn, dialogMargin());

        staticBtn.setOnClickListener(v -> {
            selectedMode[0] = SiteConfig.MODE_STATIC;
            staticBtn.setBackground(makeRounded(M3_PRIMARY_CONTAINER, M3_PRIMARY, dp(100)));
            staticBtn.setTextColor(M3_PRIMARY);
            nodeBtn.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(100)));
            nodeBtn.setTextColor(M3_MUTED);
            entryIn.setVisibility(View.GONE);
        });
        nodeBtn.setOnClickListener(v -> {
            selectedMode[0] = SiteConfig.MODE_NODE;
            nodeBtn.setBackground(makeRounded(M3_GREEN_BG, M3_GREEN_FG, dp(100)));
            nodeBtn.setTextColor(M3_GREEN_FG);
            staticBtn.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(100)));
            staticBtn.setTextColor(M3_MUTED);
            entryIn.setVisibility(View.VISIBLE);
        });

        pendingFolderLabel = new TextView(this);
        pendingFolderLabel.setText("Tap to Select Folder");
        pendingFolderLabel.setTextColor(M3_PRIMARY);
        pendingFolderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        pendingFolderLabel.setPadding(dp(14), dp(14), dp(14), dp(14));
        pendingFolderLabel.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(14)));
        pendingFolderLabel.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_FOLDER);
            } catch (Exception e) {
                Toast.makeText(this, "No folder picker available on this device", Toast.LENGTH_LONG).show();
            }
        });
        box.addView(pendingFolderLabel, dialogMargin());

        EditText portIn = makeDialogInput("Port (1024-65535)", String.valueOf(SiteConfig.nextFreePort(sites)));
        portIn.setInputType(InputType.TYPE_CLASS_NUMBER);
        portIn.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        box.addView(portIn, dialogMargin());

        EditText domainIn = makeDialogInput("Custom Domain (optional, e.g. app.1bit.sbs)", "");
        box.addView(domainIn, dialogMargin());

        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Add New Site")
                .setView(box)
                .setPositiveButton("Add", null)
                .setNegativeButton("Cancel", null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (pendingTreeUri == null) {
                Toast.makeText(this, "Select a folder first", Toast.LENGTH_SHORT).show();
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portIn.getText().toString().trim());
                if (port < 1024 || port > 65535) throw new NumberFormatException();
            } catch (Exception e) {
                Toast.makeText(this, "Invalid port (use 1024-65535)", Toast.LENGTH_SHORT).show();
                return;
            }
            for (SiteConfig existing : sites) {
                if (existing.port == port) {
                    Toast.makeText(this, "Port " + port + " is already used by " + existing.name, Toast.LENGTH_SHORT).show();
                    return;
                }
            }

            SiteConfig cfg = new SiteConfig();
            cfg.id = "s" + System.currentTimeMillis();
            String nm = nameIn.getText().toString().trim();
            cfg.name = nm.isEmpty() ? pendingFolderName : nm;
            cfg.mode = selectedMode[0];
            cfg.treeUri = pendingTreeUri.toString();
            cfg.folderName = pendingFolderName;
            cfg.entryFile = entryIn.getText().toString().trim().isEmpty() ? "index.js" : entryIn.getText().toString().trim();
            cfg.port = port;
            cfg.customDomain = domainIn.getText().toString().trim();
            cfg.autoStart = false;

            sites.add(cfg);
            SiteConfig.saveAll(this, sites);
            renderSites();
            dialog.dismiss();
        }));
        dialog.show();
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
            pendingTreeUri = uri;
            String last = uri.getLastPathSegment();
            pendingFolderName = (last != null && last.contains(":")) ? last.substring(last.indexOf(':') + 1) : (last != null ? last : "Folder");
            if (pendingFolderName.isEmpty()) pendingFolderName = "Root";
            if (pendingFolderLabel != null) {
                pendingFolderLabel.setText("Folder: " + pendingFolderName + " ✓");
                pendingFolderLabel.setTextColor(M3_GREEN_FG);
            }
        }
    }

    private void showLogsDialog(SiteConfig site) {
        ServerService.SiteRuntime rt = ServerService.RUNTIMES.get(site.id);
        String logs = (rt != null && !rt.getLogs().isEmpty()) ? rt.getLogs() : "No logs yet. Turn the site ON to view live output.";
        TextView tv = new TextView(this);
        tv.setText(logs);
        tv.setTextColor(M3_ON_SURFACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(site.name + " Logs")
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    private void startCloudflareRedirectLogin() {
        if (!cfLoginInProgress.compareAndSet(false, true)) {
            Toast.makeText(this, "Cloudflare login already in progress...", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Opening Cloudflare browser login...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                String[] session = TunnelManager.createBrowserLoginSession();
                runOnUiThread(() -> openUrl(session[0]));
                String certPem = TunnelManager.pollBrowserLoginCert(session[1], 120);
                if (certPem != null) {
                    File f = TunnelManager.getCertFile(this);
                    if (f.getParentFile() != null) f.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(certPem.getBytes(StandardCharsets.UTF_8));
                    }
                    runOnUiThread(() -> {
                        refreshTopChips();
                        Toast.makeText(this, "Cloudflare authorized! Custom domains ready.", Toast.LENGTH_LONG).show();
                    });
                } else {
                    runOnUiThread(() -> Toast.makeText(this, "Cloudflare login timed out. Try again.", Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Login error: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            } finally {
                cfLoginInProgress.set(false);
            }
        }).start();
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("URL", text));
            Toast.makeText(this, "Copied URL", Toast.LENGTH_SHORT).show();
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
        }
    }

    private EditText makeDialogInput(String hint, String value) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setHintTextColor(M3_MUTED);
        et.setTextColor(M3_ON_SURFACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        et.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(12)));
        return et;
    }

    private TextView makePillChip(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(14), dp(8), dp(14), dp(8));
        tv.setBackground(makeRounded(bg, M3_OUTLINE, dp(100)));
        return tv;
    }

    private TextView makeSmallBadge(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(dp(7), dp(3), dp(7), dp(3));
        tv.setBackground(makeRounded(bg, bg, dp(6)));
        return tv;
    }

    private TextView makeCardBtn(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(M3_ON_SURFACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(14), dp(7), dp(14), dp(7));
        tv.setBackground(makeRounded(M3_SURFACE_HIGH, M3_OUTLINE, dp(100)));
        return tv;
    }

    private LinearLayout.LayoutParams btnMargin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams dialogMargin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private GradientDrawable makeRounded(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
