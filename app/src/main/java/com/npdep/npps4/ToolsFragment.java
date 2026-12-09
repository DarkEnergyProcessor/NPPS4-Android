package com.npdep.npps4;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;

import com.chaquo.python.Kwarg;
import com.chaquo.python.PyException;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ToolsFragment extends Fragment {
    private static final byte[] EMPTY_OVERRIDE = "{}\n".getBytes(StandardCharsets.UTF_8);
    private static final ExecutorService SERVER_DATA_IO = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> saveDocument = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/yaml"), this::saveServerData);
    private final ActivityResultLauncher<String[]> loadDocument = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::loadServerData);

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_tools, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        view.findViewById(R.id.button5).setOnClickListener(button -> openServerData());
        view.findViewById(R.id.button6).setOnClickListener(button ->
                saveDocument.launch(App.SERVER_DATA_OVERRIDE_NAME));
        view.findViewById(R.id.button7).setOnClickListener(button ->
                loadDocument.launch(new String[]{"*/*"}));
        view.findViewById(R.id.button8).setOnClickListener(button -> confirmReset());
    }

    private void openServerData() {
        runFileOperation(R.string.server_data_open_error, (app, override) -> {
            if (override.createNewFile()) {
                try (OutputStream output = new FileOutputStream(override)) {
                    output.write(EMPTY_OVERRIDE);
                }
            }
            Uri uri = FileProvider.getUriForFile(app, app.getPackageName() + ".serverdata", override);
            mainHandler.post(() -> {
                if (getView() == null) {
                    return;
                }
                Intent edit = new Intent(Intent.ACTION_EDIT)
                        .setDataAndType(uri, "text/plain")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                try {
                    startActivity(edit);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(app, R.string.server_data_no_editor, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void saveServerData(@Nullable Uri destination) {
        if (destination == null) {
            return;
        }
        runFileOperation(R.string.server_data_save_error, (app, override) -> {
            try (OutputStream output = app.getContentResolver().openOutputStream(destination, "wt")) {
                if (output == null) {
                    throw new IOException("Could not open destination");
                }
                if (override.exists()) {
                    try (InputStream input = new FileInputStream(override)) {
                        copy(input, output);
                    }
                } else {
                    output.write(EMPTY_OVERRIDE);
                }
            }
            showMessage(app, R.string.server_data_saved);
        });
    }

    private void loadServerData(@Nullable Uri source) {
        if (source == null) {
            return;
        }
        runFileOperation(R.string.server_data_load_error, (app, override) -> {
            File temporary = File.createTempFile("server-data-", ".yml", override.getParentFile());
            try {
                try (InputStream input = app.getContentResolver().openInputStream(source);
                     OutputStream output = new FileOutputStream(temporary)) {
                    if (input == null) {
                        throw new IOException("Could not open source");
                    }
                    copy(input, output);
                }
                validateOverride(temporary);
                Os.rename(temporary.getAbsolutePath(), override.getAbsolutePath());
            } finally {
                if (temporary.exists() && !temporary.delete()) {
                    Log.w("ToolsFragment", "Could not delete temporary server data");
                }
            }
            showMessage(app, R.string.server_data_loaded);
        });
    }

    private static void validateOverride(File file) {
        Python python = Python.getInstance();
        PyObject path = python.getModule("pathlib").callAttr("Path", file.getAbsolutePath());
        PyObject text = path.callAttr("read_text", "utf-8");
        PyObject yaml = python.getModule("yaml").callAttr("safe_load", text);
        if (yaml != null) {
            PyObject merger = python.getModule("npps4.data.merger");
            PyObject diff = merger.get("SerializedServerDataDiff").callAttr("model_validate", yaml);
            PyObject baseline = python.getModule("npps4.data.baseline").get("server_data");
            merger.callAttr("merge", baseline.callAttr("model_copy", new Kwarg("deep", true)), diff);
        }
    }

    private void confirmReset() {
        new AlertDialog.Builder(requireContext())
                .setMessage(R.string.server_data_reset_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.server_data_reset, (dialog, which) ->
                        runFileOperation(R.string.server_data_reset_error, (app, override) -> {
                            if (override.exists() && !override.delete()) {
                                throw new IOException("Could not delete override");
                            }
                            showMessage(app, R.string.server_data_reset_done);
                        }))
                .show();
    }

    private void runFileOperation(int errorMessage, ServerDataOperation operation) {
        App app = (App) requireContext().getApplicationContext();
        SERVER_DATA_IO.execute(() -> {
            try {
                operation.run(app, app.serverDataOverride());
            } catch (IOException | ErrnoException | SecurityException | PyException e) {
                Log.e("ToolsFragment", app.getString(errorMessage), e);
                showMessage(app, errorMessage);
            }
        });
    }

    private void showMessage(App app, int message) {
        mainHandler.post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }
    }

    private interface ServerDataOperation {
        void run(App app, File override) throws IOException, ErrnoException;
    }
}
