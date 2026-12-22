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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.call.IncomingCallHost;
import com.nextvo.zenitsu.BuildConfig;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Prefs;
import com.nextvo.zenitsu.util.UpdateCheck;
import com.nextvo.zenitsu.util.Async;

import java.util.ArrayList;
import java.util.List;

/**
 * The signed-in app: five destinations under a bottom bar — Home, Ask (chat), Approvals,
 * Calls and Settings. Panels are plain views built in code and kept alive while the
 * activity lives, so switching back to a panel does not re-fetch what it already has
 * (each panel refreshes itself when it is shown, which is cheap and always current).
 *
 * The bar follows the material navigation-bar pattern: an icon over a label, with a pill
 * behind the icon of the destination you are on, so the current screen is readable at a
 * glance rather than inferred from which word happens to be bold.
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

    private static final int[] TAB_ICONS = {
        R.drawable.ic_tab_home,
        R.drawable.ic_tab_chat,
        R.drawable.ic_tab_approvals,
        R.drawable.ic_tab_calls,
        R.drawable.ic_tab_settings,
    };

    private FrameLayout container;
    private LinearLayout bottomBar;
    private final List<View> tabPills = new ArrayList<>();
    private final List<ImageView> tabIcons = new ArrayList<>();
    private final List<TextView> tabLabels = new ArrayList<>();
    private final List<Panel> panels = new ArrayList<>();
    private final String[] tabNames = { "Home", "Ask", "Approvals", "Calls", "Settings" };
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

        for (int i = 0; i < tabNames.length; i++) {
            final int index = i;

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            FrameLayout iconSlot = new FrameLayout(this);
            View pill = new View(this);
            FrameLayout.LayoutParams pillParams = new FrameLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 32));
            pillParams.gravity = Gravity.CENTER;
            iconSlot.addView(pill, pillParams);

            ImageView icon = new ImageView(this);
            icon.setImageResource(TAB_ICONS[i]);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24));
            iconParams.gravity = Gravity.CENTER;
            iconSlot.addView(icon, iconParams);
            item.addView(iconSlot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView label = new TextView(this);
            label.setText(tabNames[i]);
            label.setTextSize(11);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, Ui.dp(this, 3), 0, 0);
            item.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(v -> selectTab(index));
            tabPills.add(pill);
            tabIcons.add(icon);
            tabLabels.add(label);
            bottomBar.addView(item);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(container, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // A hairline so the bar reads as chrome above the content rather than a card
        // floating on it.
        View hairline = new View(this);
        hairline.setBackgroundColor(Ui.color(this, R.color.zenitsu_stroke));
        root.addView(hairline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));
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

        // An update is offered once per release, after the screen has settled, and never
        // over a call that happens to be starting at the same moment.
        container.postDelayed(this::maybeOfferUpdate, 4000L);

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

    /**
     * Checks the repository's releases for something newer than this build.
     *
     * Silent on every failure: an update check is advisory, so it must never surface an
     * error dialog, never interrupt anything, and never claim the build is current when
     * the check simply did not happen.
     */
    private void maybeOfferUpdate() {
        if (isFinishing() || isDestroyed()) return;
        if (CallActivity.isOpen()) return;
        final String current = BuildConfig.VERSION_NAME;
        Async.io(() -> UpdateCheck.check(current), new Async.Result<UpdateCheck.Available>() {
            @Override
            public void onSuccess(UpdateCheck.Available available) {
                if (available == null || isFinishing() || isDestroyed()) return;
                if (CallActivity.isOpen()) return;
                // One prompt per release, not one per launch.
                if (available.version.equals(Prefs.updateOfferedVersion(MainActivity.this))) return;
                Prefs.setUpdateOfferedVersion(MainActivity.this, available.version);
                SettingsPanel.offerUpdate(MainActivity.this, available, current);
            }

            @Override
            public void onError(Exception error) {
                // Advisory: a failed check is not news.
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
        for (int i = 0; i < tabLabels.size(); i++) {
            boolean selected = i == index;
            int fg = Ui.color(this, selected ? R.color.zenitsu_accent : R.color.zenitsu_muted);
            View pill = tabPills.get(i);
            pill.setBackground(selected
                    ? Ui.rounded(this, Ui.color(this, R.color.zenitsu_surface_alt), Ui.color(this, R.color.zenitsu_stroke), 16)
                    : null);
            tabIcons.get(i).setColorFilter(fg);
            TextView label = tabLabels.get(i);
            label.setTextColor(fg);
            label.setTypeface(selected ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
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
