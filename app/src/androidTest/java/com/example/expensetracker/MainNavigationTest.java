package com.example.expensetracker;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.example.expensetracker.domain.model.TokenData;
import com.example.expensetracker.presentation.ui.bottomsheet.AddEditTransactionBottomSheet;
import com.example.expensetracker.presentation.ui.fragment.budget.BudgetsFragment;
import com.example.expensetracker.presentation.ui.fragment.category.CategoriesFragment;
import com.example.expensetracker.presentation.ui.fragment.chatbot.ChatbotFragment;
import com.example.expensetracker.presentation.ui.fragment.overview.OverviewFragment;
import com.example.expensetracker.presentation.ui.fragment.transaction.TransactionsFragment;
import com.google.android.material.bottomnavigation.BottomNavigationView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class MainNavigationTest {
    private static final int[] TABS = {
            R.id.navOverview, R.id.navTransactions, R.id.navBudgets, R.id.navCategories, R.id.navChatbot
    };
    private static final String[] LABELS = {
            "Tổng quan", "Giao dịch", "Ngân sách", "Danh mục", "Chat"
    };
    private static final String[] TAGS = {
            "overview", "transactions", "budgets", "categories", "chatbot"
    };
    private static final Class<?>[] DESTINATIONS = {
            OverviewFragment.class, TransactionsFragment.class, BudgetsFragment.class,
            CategoriesFragment.class, ChatbotFragment.class
    };
    private static final String SHEET_TAG = "AddEditTransactionBottomSheet";

    private ExpenseTrackerApplication app;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void launchWithSyntheticSession() {
        assertEquals("http://localhost:5080/", BuildConfig.API_BASE_URL);
        app = ApplicationProvider.getApplicationContext();
        TokenData tokens = new TokenData("navigation-test-access", "navigation-test-refresh",
                "2099-01-01T00:00:00Z", "2099-01-01T00:00:00Z");
        assertTrue(app.sessionManager.activateSession(app.sessionManager.getSessionGeneration(),
                app.tokenManager.saveTokenData(tokens)));
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void closeSession() {
        try {
            if (scenario != null) {
                scenario.close();
            }
        } finally {
            if (app != null) {
                app.sessionManager.expireSession(app.sessionManager.getSessionGeneration(), app.tokenManager.clear());
            }
        }
    }

    @Test
    public void fiveTabsRouteInOrderAndReuseFragments() {
        scenario.onActivity(activity -> {
            BottomNavigationView bar = activity.findViewById(R.id.bottom_bar);
            assertEquals(TABS.length, bar.getMenu().size());
            assertDestination(activity, 0);
            Fragment[] visited = new Fragment[TABS.length];
            for (int index = 0; index < TABS.length; index++) {
                assertEquals(TABS[index], bar.getMenu().getItem(index).getItemId());
                assertEquals(LABELS[index], bar.getMenu().getItem(index).getTitle().toString());
                assertTrue(bar.<View>findViewById(TABS[index]).performClick());
                visited[index] = assertDestination(activity, index);
            }
            for (int index = TABS.length - 1; index >= 0; index--) {
                bar.<View>findViewById(TABS[index]).performClick();
                assertSame(visited[index], assertDestination(activity, index));
                bar.<View>findViewById(TABS[index]).performClick();
                assertSame(visited[index], assertDestination(activity, index));
            }
            assertEquals(TABS.length, activity.getSupportFragmentManager().getFragments().size());
            assertTrue((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
        });
    }

    @Test
    public void fabOpensOneExistingCreateSheetOnEachFinanceTab() {
        for (int index = 0; index < TABS.length - 1; index++) {
            int destination = index;
            scenario.onActivity(activity -> {
                activity.<View>findViewById(TABS[destination]).performClick();
                activity.<View>findViewById(R.id.fabAdd).performClick();
                activity.<View>findViewById(R.id.fabAdd).performClick();
                FragmentManager manager = activity.getSupportFragmentManager();
                AddEditTransactionBottomSheet sheet = (AddEditTransactionBottomSheet)
                        manager.findFragmentByTag(SHEET_TAG);
                assertNotNull(sheet);
                assertEquals(1, manager.getFragments().stream()
                        .filter(AddEditTransactionBottomSheet.class::isInstance).count());
                TextView title = sheet.requireView().findViewById(R.id.tvTransactionSheetTitle);
                assertEquals("Thêm giao dịch", title.getText().toString());
                assertEquals(View.GONE, sheet.requireView().findViewById(R.id.buttonDeleteTransaction).getVisibility());
            });
            scenario.onActivity(activity -> activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG)
                    .requireView().findViewById(R.id.buttonCloseTransactionSheet).performClick());
            scenario.onActivity(activity -> {
                assertNull(activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG));
                assertDestination(activity, destination);
            });
        }
    }

    @Test
    public void recreateRestoresChatAndCreateSheetAndBackDoesNotReplayTabs() {
        scenario.onActivity(activity -> activity.<View>findViewById(R.id.navChatbot).performClick());
        scenario.recreate();
        scenario.onActivity(activity -> {
            assertDestination(activity, 4);
            activity.<View>findViewById(R.id.navBudgets).performClick();
            activity.<View>findViewById(R.id.fabAdd).performClick();
            Fragment sheet = activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG);
            assertNotNull(sheet);
            EditText note = sheet.requireView().findViewById(R.id.editTransactionNote);
            note.setText("Synthetic navigation draft");
        });
        scenario.recreate();
        scenario.onActivity(activity -> {
            assertDestination(activity, 2);
            Fragment sheet = activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG);
            assertNotNull(sheet);
            EditText note = sheet.requireView().findViewById(R.id.editTransactionNote);
            assertEquals("Synthetic navigation draft", note.getText().toString());
        });
        waitFor("The restored sheet did not gain window focus", () -> sheetWindowReady(false));
        scenario.onActivity(activity -> {
            AddEditTransactionBottomSheet sheet = (AddEditTransactionBottomSheet)
                    activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG);
            View decor = sheet.requireDialog().getWindow().getDecorView();
            ViewCompat.getWindowInsetsController(decor).hide(WindowInsetsCompat.Type.ime());
        });
        waitFor("IME remained visible before Back", () -> sheetWindowReady(true));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        waitFor("Back did not close the restored sheet", () -> {
            AtomicBoolean closed = new AtomicBoolean();
            scenario.onActivity(activity -> closed.set(
                    activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG) == null));
            return closed.get();
        });
        scenario.onActivity(activity -> {
            assertDestination(activity, 2);
            assertNull(activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG));
            activity.getOnBackPressedDispatcher().onBackPressed();
        });
        // System Back can stop a task-root activity instead of finishing it.
        waitFor("System Back did not leave the main screen", () -> {
            Lifecycle.State state = scenario.getState();
            return state == Lifecycle.State.CREATED || state == Lifecycle.State.DESTROYED;
        });
    }

    private boolean sheetWindowReady(boolean requireHiddenIme) {
        AtomicBoolean ready = new AtomicBoolean();
        scenario.onActivity(activity -> {
            AddEditTransactionBottomSheet sheet = (AddEditTransactionBottomSheet)
                    activity.getSupportFragmentManager().findFragmentByTag(SHEET_TAG);
            View decor = sheet.requireDialog().getWindow().getDecorView();
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(decor);
            ready.set(decor.hasWindowFocus() && insets != null
                    && (!requireHiddenIme || !insets.isVisible(WindowInsetsCompat.Type.ime())));
        });
        return ready.get();
    }

    private static void waitFor(String failure, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 5_000L;
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            SystemClock.sleep(50);
        }
        assertTrue(failure, condition.getAsBoolean());
    }

    @Test
    public void fabAndBottomNavigationClearSystemBarsAndContentWithIme() {
        scenario.onActivity(activity -> {
            View root = activity.findViewById(R.id.main_root);
            View bar = activity.findViewById(R.id.bottom_bar);
            View fab = activity.findViewById(R.id.fabAdd);
            View content = activity.findViewById(R.id.nav_host_fragment);
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
            assertNotNull(insets);
            int systemBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            assertTrue(systemBottom > 0);
            Rect rootBounds = bounds(root);
            Rect barBounds = bounds(bar);
            Rect fabBounds = bounds(fab);
            assertTrue(barBounds.bottom <= rootBounds.bottom - systemBottom);
            assertTrue(fabBounds.bottom < barBounds.top);
            assertTrue(bounds(content).bottom <= fabBounds.top);
            assertTrue(fabBounds.right > rootBounds.centerX());
            assertEquals("Thêm giao dịch", fab.getContentDescription().toString());

            int imeHeight = systemBottom + 160;
            ViewCompat.dispatchApplyWindowInsets(root, new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeHeight))
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build());
            assertEquals(imeHeight, root.getPaddingBottom());
            assertEquals(View.GONE, fab.getVisibility());
            activity.<View>findViewById(R.id.navChatbot).performClick();
            ViewCompat.dispatchApplyWindowInsets(root, insets);
            assertDestination(activity, 4);
            activity.<View>findViewById(R.id.navCategories).performClick();
            assertDestination(activity, 3);
        });
    }

    private static Fragment assertDestination(MainActivity activity, int index) {
        BottomNavigationView bar = activity.findViewById(R.id.bottom_bar);
        assertEquals(TABS[index], bar.getSelectedItemId());
        FragmentManager manager = activity.getSupportFragmentManager();
        Fragment fragment = manager.findFragmentByTag(TAGS[index]);
        assertNotNull(fragment);
        assertEquals(DESTINATIONS[index], fragment.getClass());
        assertTrue(fragment.isVisible());
        assertEquals(1, manager.getFragments().stream()
                .filter(item -> item.getId() == R.id.nav_host_fragment && !item.isHidden()).count());
        assertEquals(0, manager.getBackStackEntryCount());
        int visibility = index == 4 ? View.GONE : View.VISIBLE;
        assertEquals(visibility, activity.findViewById(R.id.transaction_action_area).getVisibility());
        assertEquals(visibility, activity.findViewById(R.id.fabAdd).getVisibility());
        return fragment;
    }

    private static Rect bounds(View view) {
        int[] origin = new int[2];
        view.getLocationInWindow(origin);
        return new Rect(origin[0], origin[1], origin[0] + view.getWidth(), origin[1] + view.getHeight());
    }
}
