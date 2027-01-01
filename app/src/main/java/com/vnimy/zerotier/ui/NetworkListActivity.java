package com.vnimy.zerotier.ui;

import android.os.Bundle;
import android.view.KeyEvent;

import androidx.fragment.app.Fragment;

import com.vnimy.zerotier.R;

/**
 * PS Portal 主页面容器 Activity。
 * Modified for PS Portal edition (2027-01-01):
 * - 不使用 AppCompat OverflowMenu / PopupWindow，避免 Sony 系统空指针闪退
 * - 不在启动时弹出系统通知权限或 AlertDialog（Portal 精简系统无标准通知设置页）
 */
public class NetworkListActivity extends SingleFragmentActivity {

    @Override
    protected boolean showPortalHeaderBar() {
        return false;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    public Fragment createFragment() {
        return new NetworkListFragment();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            Fragment f = getSupportFragmentManager().findFragmentById(R.id.fragmentContainer);
            if (f instanceof NetworkListFragment && ((NetworkListFragment) f).handleBackPress()) {
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }
}
