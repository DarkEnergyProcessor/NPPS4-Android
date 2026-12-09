package com.npdep.npps4;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import com.chaquo.python.android.PyApplication;

import java.io.File;
import java.util.Objects;

public class App extends PyApplication {
    static final String SERVER_DATA_OVERRIDE_NAME = "server_data_override.yml";
    static final String DATA_DIRECTORY_NAME = "NPPS4";
    static final String SERVER_HOST = "host";
    static final String SERVER_PORT = "port";
    static final String DEFAULT_SERVER_HOST = "127.0.0.1";
    static final int DEFAULT_SERVER_PORT = 51376;

    SharedPreferences serverPreferences() {
        return getSharedPreferences("server", MODE_PRIVATE);
    }

    File serverDataOverride() {
        return new File(Objects.requireNonNull(getExternalFilesDir(DATA_DIRECTORY_NAME)),
                SERVER_DATA_OVERRIDE_NAME);
    }

    @Override
    public void onCreate() {
        String datadir = Objects.requireNonNull(getExternalFilesDir("NPPS4")).toString();

        try {
            Os.setenv("PYTHONDONTWRITEBYTECODE", "1", true);
            Os.setenv("NPPS4_CONFIG_MAIN_DATADIR", datadir, false);
            Os.setenv("NPPS4_CONFIG_DATABASE_URL", "sqlite+aiosqlite:///" + datadir + "/main.sqlite3", false);
        } catch (ErrnoException ignored) {}
        loadManifestEnvVars();

        super.onCreate();
        ((AndroidPlatform) Python.getPlatform()).redirectStdioToLogcat();
    }

    private void loadManifestEnvVars() {
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(
                    getPackageName(),
                    PackageManager.GET_META_DATA
            );

            Bundle bundle = ai.metaData;
            if (bundle != null) {
                for (String key : bundle.keySet()) {
                    // Load keys prefixed with "env." to avoid
                    if (key.startsWith("env.")) {
                        String envKey = key.substring(4);
                        String envValue = bundle.getString(key);

                        if (envValue != null) {
                            try {
                                Os.setenv(envKey, envValue, false);
                                Log.d("App", "Set env var: " + envKey + "=" + envValue);
                            } catch (ErrnoException e) {
                                Log.e("App", "Failed to set env var: " + envKey, e);
                            }
                        }
                    }
                }
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.e("App", "Failed to load meta-data", e);
        }
    }
}
