package com.vnimy.zerotier.ui;

import android.view.KeyEvent;

import androidx.fragment.app.Fragment;

import com.vnimy.zerotier.R;

/**
 * 独立 Planet 设置页面（普通 Activity，不依赖 PopupWindow / AlertDialog / 文件选择器 / 摄像头）。
 * Added for PS Portal edition (2027-01-01).
 */
public class PlanetSettingsActivity extends SingleFragmentActivity {
    @Override
    public Fragment createFragment() {
        return new PlanetSettingsFragment();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            Fragment f = getSupportFragmentManager().findFragmentById(R.id.fragmentContainer);
            if (f instanceof PlanetSettingsFragment && ((PlanetSettingsFragment) f).handleBackPress()) {
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }
}
