package com.vnimy.zerotier.ui;

import androidx.fragment.app.Fragment;

/**
 * 脱敏诊断与日志导出页面 Activity。
 * Added for PS Portal edition (2027-01-01).
 */
public class DiagnosticsActivity extends SingleFragmentActivity {
    @Override
    public Fragment createFragment() {
        return new DiagnosticsFragment();
    }
}
