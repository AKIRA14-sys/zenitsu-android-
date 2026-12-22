package com.nextvo.zenitsu.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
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
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;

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
 *
 * A navigation drawer sits behind the hamburger for the things a five-slot bar has no
 * room for without crowding: the same five destinations at a readable size, plus the
 * update check and sign-out. The drawer is not the only way to reach any of them — the
 * bar still switches destinations on its own — so nothing becomes drawer-only.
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
    private DrawerLayout drawerLayout;
    private final List<View> tabPills = new ArrayList<>();
    private final List<ImageView> tabIcons = new ArrayList<>();
    private final List<TextView> tabLabels = new ArrayList<>();
    private final List<ImageView> drawerIcons = new ArrayList<>();
    private final List<TextView> drawerLabels = new ArrayList<>();
    private final List<Panel> panels = new ArrayList<>();
    private final String[] tabNames = { "Home", "Ask", "Approvals", "Calls", "Settings" };
    private int currentTab = 0;

    private ChatPanel chatPanel;
    private SettingsPanel settingsPanel;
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

        drawerLayout = new DrawerLayout(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(buildAppBar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(container, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // A hairline so the bar reads as chrome above the content rather than a card
        // floating on it.
        View hairline = new View(this);
        hairline.setBackgroundColor(Ui.color(this, R.color.zenitsu_stroke));
        root.addView(hairline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));
        root.addView(bottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        drawerLayout.addView(root, new DrawerLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DrawerLayout.LayoutParams drawerParams = new DrawerLayout.LayoutParams(
                Ui.dp(this, 300), ViewGroup.LayoutParams.MATCH_PARENT, GravityCompat.START);
        drawerLayout.addView(buildDrawer(), drawerParams);
        setContentView(drawerLayout);

        panels.add(new HomePanel(this));
        chatPanel = new ChatPanel(this);
        panels.add(chatPanel);
        panels.add(new ApprovalsPanel(this));
        panels.add(new CallsPanel(this));
        settingsPanel = new SettingsPanel(this);
        panels.add(settingsPanel);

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
                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    drawerLayout.closeDrawer(GravityCompat.START);
                    return;
                }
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
        for (int i = 0; i < drawerLabels.size(); i++) {
            boolean selected = i == index;
            int fg = Ui.color(this, selected ? R.color.zenitsu_accent : R.color.zenitsu_muted);
            drawerIcons.get(i).setColorFilter(fg);
            TextView label = drawerLabels.get(i);
            label.setTextColor(fg);
            label.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        panels.get(index).onShown();
    }

    /**
     * The chrome above the panels: a hamburger that opens the drawer and the app name.
     *
     * The panels each print their own heading, so this bar carries the brand rather than
     * repeating the section name twice in the same column.
     */
    private View buildAppBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.color(this, R.color.zenitsu_bg));
        bar.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 2));

        ImageView menuButton = new ImageView(this);
        menuButton.setImageResource(R.drawable.ic_menu);
        menuButton.setColorFilter(Ui.color(this, R.color.zenitsu_text));
        menuButton.setContentDescription("Open navigation");
        menuButton.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        menuButton.setOnClickListener(v -> drawerLayout.openDrawer(GravityCompat.START));
        bar.addView(menuButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Zenitsu");
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Ui.color(this, R.color.zenitsu_text));
        title.setPadding(Ui.dp(this, 12), 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return bar;
    }

    /**
     * The drawer: who is signed in, the five destinations, and the two account actions
     * the bottom bar has no room for. Every destination is also on the bar, so the drawer
     * is a second route rather than a hidden one.
     */
    private View buildDrawer() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Ui.color(this, R.color.zenitsu_surface));
        panel.setPadding(Ui.dp(this, 16), Ui.dp(this, 28), Ui.dp(this, 16), Ui.dp(this, 20));

        TextView brand = new TextView(this);
        brand.setText("Zenitsu for NEXTVO Admin");
        brand.setTextSize(15);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(Ui.color(this, R.color.zenitsu_text));
        panel.addView(brand);

        String email = SessionManager.get(this).email();
        TextView account = new TextView(this);
        account.setText(email == null || email.isEmpty() ? "Signed in as administrator" : email);
        account.setTextSize(13);
        account.setTextColor(Ui.color(this, R.color.zenitsu_muted));
        account.setPadding(0, Ui.dp(this, 4), 0, 0);
        panel.addView(account);

        TextView version = new TextView(this);
        version.setText("Version " + BuildConfig.VERSION_NAME);
        version.setTextSize(12);
        version.setTextColor(Ui.color(this, R.color.zenitsu_muted));
        version.setPadding(0, Ui.dp(this, 2), 0, 0);
        panel.addView(version);

        panel.addView(drawerDivider());

        for (int i = 0; i < tabNames.length; i++) {
            final int index = i;
            panel.addView(drawerItem(tabNames[i], TAB_ICONS[i], () -> selectTab(index), true));
        }

        panel.addView(drawerDivider());
        panel.addView(drawerItem("Check for updates", R.drawable.ic_refresh, () -> {
            if (settingsPanel != null) settingsPanel.checkForUpdates();
        }, false));
        panel.addView(drawerItem("Sign out", R.drawable.ic_logout, () -> {
            if (settingsPanel != null) settingsPanel.signOut();
        }, false));

        return panel;
    }

    private View drawerDivider() {
        View line = new View(this);
        line.setBackgroundColor(Ui.color(this, R.color.zenitsu_stroke));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1));
        params.topMargin = Ui.dp(this, 14);
        params.bottomMargin = Ui.dp(this, 6);
        line.setLayoutParams(params);
        return line;
    }

    /** One drawer row. `track` marks the five destinations so {@link #selectTab} can paint them. */
    private LinearLayout drawerItem(String label, int iconRes, Runnable action, boolean track) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 13), Ui.dp(this, 10), Ui.dp(this, 13));

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setColorFilter(Ui.color(this, R.color.zenitsu_muted));
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));

        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(15);
        text.setTextColor(Ui.color(this, R.color.zenitsu_text));
        text.setPadding(Ui.dp(this, 14), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (track) {
            drawerIcons.add(icon);
            drawerLabels.add(text);
        }

        row.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            action.run();
        });
        return row;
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
