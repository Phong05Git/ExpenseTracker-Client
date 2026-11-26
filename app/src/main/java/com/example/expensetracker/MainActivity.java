
package com.example.expensetracker;

import android.content.Intent;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;

import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.presentation.ui.activity.LoginActivity;
import com.example.expensetracker.presentation.ui.activity.ProfileActivity;
import com.example.expensetracker.presentation.ui.bottomsheet.AddEditTransactionBottomSheet;
import com.example.expensetracker.presentation.ui.fragment.budget.BudgetsFragment;
import com.example.expensetracker.presentation.ui.fragment.category.CategoriesFragment;
import com.example.expensetracker.presentation.ui.fragment.chatbot.ChatbotFragment;
import com.example.expensetracker.presentation.ui.fragment.overview.OverviewFragment;
import com.example.expensetracker.presentation.ui.fragment.transaction.TransactionsFragment;
import com.example.expensetracker.presentation.viewmodel.TransactionViewModel;
import com.example.expensetracker.security.IdleTimeoutManager;
import com.example.expensetracker.security.ScreenSecurityHelper;
import com.google.android.material.bottomnavigation.BottomNavigationView;

import javax.inject.Inject;

import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

@AndroidEntryPoint
public class MainActivity extends AppCompatActivity {

    private static final String TRANSACTION_SHEET_TAG = "AddEditTransactionBottomSheet";

    private enum Destination {
        OVERVIEW(R.id.navOverview, "overview", OverviewFragment.class),
        TRANSACTIONS(R.id.navTransactions, "transactions", TransactionsFragment.class),
        BUDGETS(R.id.navBudgets, "budgets", BudgetsFragment.class),
        CATEGORIES(R.id.navCategories, "categories", CategoriesFragment.class),
        CHAT(R.id.navChatbot, "chatbot", ChatbotFragment.class);

        final int menuId;
        final String tag;
        final Class<? extends Fragment> fragmentClass;

        Destination(int menuId, String tag, Class<? extends Fragment> fragmentClass) {
            this.menuId = menuId;
            this.tag = tag;
            this.fragmentClass = fragmentClass;
        }
    }

    private BottomNavigationView bottomNavigation;
    private View fabArea;
    private View fabAdd;
    private boolean imeVisible;
    private TransactionViewModel transactionViewModel;

    @Inject
    SessionManager sessionManager;

    @Inject
    IdleTimeoutManager idleTimeoutManager;

    @Inject
    ScreenSecurityHelper screenSecurityHelper;

    private final CompositeDisposable sessionDisposables =
            new CompositeDisposable();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        screenSecurityHelper.enable(this);

        if (!sessionManager.isSessionActive()) {
            openLoginActivity();
            return;
        }

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        bottomNavigation = findViewById(R.id.bottom_bar);
        fabArea = findViewById(R.id.transaction_action_area);
        fabAdd = findViewById(R.id.fabAdd);
        transactionViewModel = new ViewModelProvider(this).get(TransactionViewModel.class);

        setupListeners();
        setupWindowInsets();
        observeSessionExpired();

        Destination restored = getCurrentDestination();
        if (restored == null) {
            showDestination(Destination.OVERVIEW);
        } else {
            updateNavigation(restored);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (sessionManager.isSessionActive()) {
            idleTimeoutManager.start();
        }
    }

    @Override
    protected void onPause() {
        idleTimeoutManager.stop();
        super.onPause();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN
                || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_MOVE) {
            idleTimeoutManager.reset();
        }

        return super.dispatchTouchEvent(event);
    }

    private void setupListeners() {
        bottomNavigation.setOnItemSelectedListener(item -> {
            for (Destination destination : Destination.values()) {
                if (destination.menuId == item.getItemId()) {
                    return showDestination(destination);
                }
            }
            return false;
        });
        findViewById(R.id.iconNotification).setOnClickListener(v ->
                showNotImplementedMessage(getString(R.string.main_notifications)));
        findViewById(R.id.iconAccount).setOnClickListener(v -> openProfile());
        fabAdd.setOnClickListener(v -> openAddTransaction());
    }

    private void setupWindowInsets() {
        View root = findViewById(R.id.main_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safeArea = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            view.setPadding(safeArea.left, safeArea.top, safeArea.right,
                    Math.max(safeArea.bottom, ime.bottom));
            updateFab(getCurrentDestination());
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void observeSessionExpired() {
        sessionDisposables.add(
                sessionManager
                        .observeSessionExpired()
                        .observeOn(AndroidSchedulers.mainThread())
                        .filter(ignored -> sessionManager.isSessionExpired())
                        .subscribe(
                                value -> openLoginActivity()
                        )
        );
    }

    private void openLoginActivity() {
        idleTimeoutManager.stop();

        Intent intent = new Intent(
                this,
                LoginActivity.class
        );

        intent.setFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TASK
        );

        startActivity(intent);
        finish();
    }

    private boolean showDestination(Destination destination) {
        if (!sessionManager.isSessionActive()) {
            openLoginActivity();
            return false;
        }

        FragmentManager manager = getSupportFragmentManager();
        if (manager.isStateSaved()) {
            return false;
        }

        Destination current = getCurrentDestination();
        if (current == destination) {
            return true;
        }

        FragmentTransaction transaction = manager.beginTransaction().setReorderingAllowed(true);
        if (current != null) {
            transaction.hide(manager.findFragmentByTag(current.tag));
        }

        Fragment target = manager.findFragmentByTag(destination.tag);
        if (target == null) {
            target = manager.getFragmentFactory().instantiate(
                    getClassLoader(), destination.fragmentClass.getName());
            transaction.add(R.id.nav_host_fragment, target, destination.tag);
        } else {
            transaction.show(target);
        }

        transaction.commitNow();
        updateNavigation(destination);
        return true;
    }

    private Destination getCurrentDestination() {
        FragmentManager manager = getSupportFragmentManager();
        for (Destination destination : Destination.values()) {
            Fragment fragment = manager.findFragmentByTag(destination.tag);
            if (fragment != null && fragment.isAdded() && !fragment.isHidden()) {
                return destination;
            }
        }
        return null;
    }

    private void updateNavigation(Destination destination) {
        bottomNavigation.getMenu().findItem(destination.menuId).setChecked(true);
        updateFab(destination);
    }

    private void updateFab(@Nullable Destination destination) {
        int visibility = destination == null || destination == Destination.CHAT || imeVisible
                ? View.GONE : View.VISIBLE;
        fabAdd.setVisibility(visibility);
        fabArea.setVisibility(visibility);
    }

    private void showNotImplementedMessage(String featureName) {
        Toast.makeText(
                this,
                featureName + " chưa được triển khai.",
                Toast.LENGTH_SHORT
        ).show();
    }

    private void openProfile() {
        if (!sessionManager.isSessionActive()) {
            openLoginActivity();
            return;
        }

        startActivity(
                new Intent(
                        this,
                        ProfileActivity.class
                )
        );
    }

    private void openAddTransaction() {
        if (!sessionManager.isSessionActive()) {
            openLoginActivity();
            return;
        }

        FragmentManager manager = getSupportFragmentManager();
        if (fabArea.getVisibility() != View.VISIBLE || manager.isStateSaved()
                || manager.findFragmentByTag(TRANSACTION_SHEET_TAG) != null) {
            return;
        }

        transactionViewModel.resetTransactionAction();
        AddEditTransactionBottomSheet.newCreateInstance()
                .showNow(manager, TRANSACTION_SHEET_TAG);
    }

    @Override
    protected void onDestroy() {
        sessionDisposables.clear();
        super.onDestroy();
    }
}
