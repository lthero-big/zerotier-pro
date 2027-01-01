package com.vnimy.zerotier.ui;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.vnimy.zerotier.R;

/**
 * 单片段 Activity 基类（PS Portal 横屏适配版：无 AppCompat ActionBar / OverflowMenu，支持手柄返回与焦点）。
 * Modified for PS Portal edition (2027-01-01).
 */
public abstract class SingleFragmentActivity extends AppCompatActivity {
    private static final String TAG = "SingleFragmentActivity";

    public abstract Fragment createFragment();

    /**
     * 主页面返回 false 以使用自定义完整顶部导航栏；子页面默认返回 true 显示标题与返回按钮。
     */
    protected boolean showPortalHeaderBar() {
        return true;
    }

    @Override
    public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_fragment);
        applyPortalHeaderAndInsets();

        FragmentManager supportFragmentManager = getSupportFragmentManager();
        Fragment existing = supportFragmentManager.findFragmentById(R.id.fragmentContainer);
        if (existing == null) {
            Fragment created = createFragment();
            setArgs(created);
            supportFragmentManager.beginTransaction().add(R.id.fragmentContainer, created).commit();
            return;
        }
        setArgs(existing);
    }

    private void applyPortalHeaderAndInsets() {
        final View root = findViewById(R.id.root);
        final View content = findViewById(R.id.fragmentContainer);
        final View statusBarScrim = findViewById(R.id.statusBarScrim);
        final View headerBar = findViewById(R.id.portal_header_bar);
        final View headerDivider = findViewById(R.id.portal_header_divider);
        final Button backButton = findViewById(R.id.portal_back_button);
        final TextView titleView = findViewById(R.id.portal_header_title);

        if (showPortalHeaderBar()) {
            headerBar.setVisibility(View.VISIBLE);
            headerDivider.setVisibility(View.VISIBLE);
            titleView.setText(getTitle());
            backButton.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        } else {
            headerBar.setVisibility(View.GONE);
            headerDivider.setVisibility(View.GONE);
        }

        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(false);
        }

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            ViewGroup.LayoutParams lp = statusBarScrim.getLayoutParams();
            if (lp.height != bars.top) {
                lp.height = bars.top;
                statusBarScrim.setLayoutParams(lp);
            }
            content.setPadding(bars.left, 0, bars.right, Math.max(bars.bottom, ime.bottom));
            return WindowInsetsCompat.CONSUMED;
        });
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // DualSense ○ 键（KEYCODE_BUTTON_B）在非输入框焦点时支持返回上一页
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B && showPortalHeaderBar()) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void setArgs(Fragment fragment) {
        Bundle extras;
        Intent intent = getIntent();
        if (intent != null && (extras = intent.getExtras()) != null && !fragment.isAdded()) {
            try {
                fragment.setArguments(extras);
            } catch (IllegalArgumentException unused) {
                Log.e(TAG, "Exception setting arguments on fragment");
            }
        }
    }
}
