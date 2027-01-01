package com.vnimy.zerotier.service;

import android.content.Context;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.zerotier.sdk.DataStoreGetListener;
import com.zerotier.sdk.DataStorePutListener;

import com.vnimy.zerotier.util.Constants;
import com.vnimy.zerotier.util.PlanetSyncer;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * ZeroTier 文件数据源（持久化本机身份 identity.public / identity.secret 及自定义 Planet 重定向）。
 *
 * Modified for PS Portal edition (2027-01-01).
 */
public class DataStore implements DataStoreGetListener, DataStorePutListener {

    private static final String TAG = "DataStore";

    private final Context context;

    public DataStore(Context context) {
        this.context = context;
    }

    @Override
    public int onDataStorePut(String name, byte[] buffer, boolean secure) {
        // 不打印敏感文件内容，仅记录文件名
        Log.d(TAG, "Writing File: " + name);
        // 保护自定义 Planet 文件不被 core 覆盖
        if (hookPlanetFile(name)) {
            return 0;
        }
        try {
            if (name.contains("/")) {
                File dir = new File(this.context.getFilesDir(), name.substring(0, name.lastIndexOf('/')));
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                try (FileOutputStream fos = new FileOutputStream(
                        new File(dir, name.substring(name.lastIndexOf('/') + 1)))) {
                    fos.write(buffer);
                    fos.flush();
                }
                return 0;
            }
            try (FileOutputStream fos = this.context.openFileOutput(name, Context.MODE_PRIVATE)) {
                fos.write(buffer);
                fos.flush();
            }
            return 0;
        } catch (FileNotFoundException e) {
            Log.e(TAG, "FileNotFound writing " + name, e);
            return -1;
        } catch (IOException e2) {
            StringWriter stringWriter = new StringWriter();
            e2.printStackTrace(new PrintWriter(stringWriter));
            Log.e(TAG, stringWriter.toString());
            return -2;
        } catch (IllegalArgumentException e3) {
            StringWriter stringWriter2 = new StringWriter();
            e3.printStackTrace(new PrintWriter(stringWriter2));
            Log.e(TAG, stringWriter2.toString());
            return -3;
        }
    }

    @Override
    public int onDelete(String name) {
        boolean deleted;
        Log.d(TAG, "Deleting File: " + name);
        // 保护自定义 Planet 文件
        if (hookPlanetFile(name)) {
            return 0;
        }
        if (name.contains("/")) {
            File file = new File(this.context.getFilesDir(), name);
            deleted = !file.exists() || file.delete();
        } else {
            deleted = this.context.deleteFile(name);
        }
        return !deleted ? 1 : 0;
    }

    @Override
    public long onDataStoreGet(String name, byte[] out_buffer) {
        Log.d(TAG, "Reading File: " + name);
        if (hookPlanetFile(name)) {
            name = Constants.FILE_CUSTOM_PLANET;
        }
        try {
            File target;
            if (name.contains("/")) {
                File dir = new File(this.context.getFilesDir(), name.substring(0, name.lastIndexOf('/')));
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                target = new File(dir, name.substring(name.lastIndexOf('/') + 1));
                if (!target.exists()) {
                    return 0;
                }
            } else {
                target = new File(this.context.getFilesDir(), name);
                if (!target.exists()) {
                    return -1;
                }
            }
            try (FileInputStream fis = new FileInputStream(target)) {
                int total = 0;
                while (total < out_buffer.length) {
                    int read = fis.read(out_buffer, total, out_buffer.length - total);
                    if (read <= 0) {
                        break;
                    }
                    total += read;
                }
                return total;
            }
        } catch (FileNotFoundException unused) {
            return -1;
        } catch (IOException e) {
            Log.e(TAG, "IOException reading " + name, e);
            return -2;
        } catch (Exception e) {
            Log.e(TAG, "Error reading " + name, e);
            return -3;
        }
    }

    /**
     * 判断是否重定向 planet 读取到自定义 Planet 文件。
     * 仅在开关打开且自定义文件通过校验时才重定向，否则回退官方内置 Planet。
     */
    boolean hookPlanetFile(String name) {
        if (Constants.FILE_PLANET.equals(name)) {
            boolean enabled = PreferenceManager
                    .getDefaultSharedPreferences(this.context)
                    .getBoolean(Constants.PREF_PLANET_USE_CUSTOM, false);
            if (!enabled) {
                return false;
            }
            File custom = new File(this.context.getFilesDir(), Constants.FILE_CUSTOM_PLANET);
            return PlanetSyncer.validatePlanetFile(custom) == null;
        }
        return false;
    }

    /**
     * 安全读取已持久化的 10 位十六进制公开 Node ID（仅读取 identity.public 前缀，绝不触碰 identity.secret）。
     */
    public static String readPersistedNodeId(Context context) {
        File pubFile = new File(context.getFilesDir(), Constants.FILE_IDENTITY_PUBLIC);
        if (!pubFile.isFile()) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(pubFile))) {
            String line = reader.readLine();
            if (line == null) {
                return null;
            }
            int colon = line.indexOf(':');
            String id = (colon > 0 ? line.substring(0, colon) : line).trim().toLowerCase();
            if (id.matches("[0-9a-f]{10}")) {
                return id;
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
