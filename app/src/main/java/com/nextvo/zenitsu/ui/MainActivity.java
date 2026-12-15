package com.nextvo.zenitsu.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.call.IncomingCallHost;
import com.nextvo.zenitsu.data.SessionManager;

import java.util.ArrayList;
import java.util.List;

/**
 * The signed-in app: five destinations under a bottom bar — Home, Ask (chat), Approvals,
 * Calls and Settings. Panels are plain views built in code and kept alive while the
 * activity lives, so switching back to a panel does not re-fetch what it already has
 * (each panel refreshes itself when it is shown, which is cheap and always current).
 */
public class MainActivity extends AppCompatActivity {
    public interface Panel {
        View view();
        /** Called when this panel becomes visible; refresh current data here. */
        void onShown();
    }

    private static final String TAB_HOME = "home";
    private static final String TAB_APPROVALS = "approvals";
    private static final String TAB_CALLS = "calls";

    private FrameLayout container;
    private LinearLayout bottomBar;
    private final List<TextView> tabs = new ArrayList<>();
    private final List<Panel> panels = new ArrayList<>();
    private final String[] tabLabels = { "Home", "Ask", "Approvals", "Calls", "Settings" };
    private int currentTab = 0;

    private ChatPanel chatPanel;
    private SessionManager.Listener sessionListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SessionManager session = SessionManager.get(this);
        if (!session.isSignedIn()) {
            openLogin();
            return;
        }

        container = new FrameLayout(this);
        container.setBackgroundColor(Ui.color(this, R.color.zenitsu_bg));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setBackgroundColor(Ui.color(this, R.color.zenitsu_surface));
        bottomBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));

        for (int i = 0; i < tabLabels.length; i++) {
            final int index = i;
            TextView tab = new TextView(this);
            tab.setText(tabLabels[i]);
            tab.setGravity(Gravity.CENTER);
            tab.setTextSize(13);
            tab.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tab.setLayoutParams(params);
            tab.setOnClickListener(v -> selectTab(index));
            tabs.add(tab);
            bottomBar.addView(tab);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(container, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        panels.add(new HomePanel(this));
        chatPanel = new ChatPanel(this);
        panels.add(chatPanel);
        panels.add(new ApprovalsPanel(this));
        panels.add(new CallsPanel(this));
        panels.add(new SettingsPanel(this));

        String startTab = getIntent().getStringExtra("open_tab");
        if (TAB_HOME.equals(startTab)) currentTab = 0;
        if (TAB_CALLS.equals(startTab)) currentTab = 3;
        if (TAB_APPROVALS.equals(startTab)) currentTab = 2;

        selectTab(currentTab);

        // A 401 that could not be refreshed ends the session; return to sign-in once.
        sessionListener = reason -> {
            if (isFinishing() || isDestroyed()) return;
            openLogin();
        };
        session.addListener(sessionListener);

        ensureNotificationPermission();

        // Make sure the FCM token is registered now that a session exists.
        IncomingCallHost.requestTokenSync(this);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (currentTab == 1 && chatPanel != null && chatPanel.isInConversation()) {
                    chatPanel.showList();
                    return;
                }
                if (currentTab != 0) {
                    selectTab(0);
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String tab = intent.getStringExtra("open_tab");
        if (TAB_HOME.equals(tab)) selectTab(0);
        if (TAB_CALLS.equals(tab)) selectTab(3);
        if (TAB_APPROVALS.equals(tab)) selectTab(2);
    }

    /** Android 13+ requires the notification permission to be requested at runtime. */
    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.POST_NOTIFICATIONS }, 8100);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!SessionManager.get(this).isSignedIn()) {
            openLogin();
            return;
        }
        if (currentTab >= 0 && currentTab < panels.size()) panels.get(currentTab).onShown();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        SessionManager.get(this).removeListener(sessionListener);
    }

    public void selectTab(int index) {
        if (index < 0 || index >= panels.size()) return;
        currentTab = index;
        container.removeAllViews();
        View view = panels.get(index).view();
        container.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        for (int i = 0; i < tabs.size(); i++) {
            TextView tab = tabs.get(i);
            tab.setTextColor(i == index ? Ui.color(this, R.color.zenitsu_accent) : Ui.color(this, R.color.zenitsu_muted));
            tab.setTypeface(i == index ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        }
        panels.get(index).onShown();
    }

    public void openChat(String conversationId) {
        selectTab(1);
        if (chatPanel != null) chatPanel.openConversation(conversationId);
    }

    public void openCall() {
        startActivity(CallActivity.outgoingIntent(this));
    }

    private void openLogin() {
        SessionManager.get(this).removeListener(sessionListener);
        Intent intent = new Intent(this, LoginActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }
}
