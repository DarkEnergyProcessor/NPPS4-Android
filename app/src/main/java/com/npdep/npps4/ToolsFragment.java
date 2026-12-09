package com.npdep.npps4;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.widget.EditText;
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

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ToolsFragment extends Fragment {
    private static final byte[] EMPTY_OVERRIDE = "{}\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SQLITE_HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final ExecutorService FILE_IO = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> saveDocument = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/yaml"), this::saveServerData);
    private final ActivityResultLauncher<String[]> loadDocument = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::loadServerData);
    private final ActivityResultLauncher<String> exportDatabaseDocument = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/vnd.sqlite3"), this::exportDatabase);
    private final ActivityResultLauncher<String[]> importDatabaseDocument = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::confirmDatabaseImport);

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_tools, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        view.findViewById(R.id.button2).setOnClickListener(button -> chooseDatabaseExportDestination());
        view.findViewById(R.id.button3).setOnClickListener(button ->
                importDatabaseDocument.launch(new String[]{"*/*"}));
        view.findViewById(R.id.button4).setOnClickListener(button -> confirmDatabaseReset());
        view.findViewById(R.id.button5).setOnClickListener(button -> openServerData());
        view.findViewById(R.id.button6).setOnClickListener(button ->
                saveDocument.launch(App.SERVER_DATA_OVERRIDE_NAME));
        view.findViewById(R.id.button7).setOnClickListener(button ->
                loadDocument.launch(new String[]{"*/*"}));
        view.findViewById(R.id.button8).setOnClickListener(button -> confirmReset());
        SharedPreferences preferences = ((App) requireActivity().getApplication()).serverPreferences();
        EditText hostInput = view.findViewById(R.id.server_host);
        EditText portInput = view.findViewById(R.id.server_port);
        hostInput.setText(preferences.getString(App.SERVER_HOST, App.DEFAULT_SERVER_HOST));
        portInput.setText(Integer.toString(preferences.getInt(App.SERVER_PORT, App.DEFAULT_SERVER_PORT)));
        view.findViewById(R.id.button9).setOnClickListener(button -> {
            String host = hostInput.getText().toString().trim();
            if (host.isEmpty()) {
                hostInput.setError(getString(R.string.server_host_required));
                return;
            }

            int port;
            try {
                port = Integer.parseInt(portInput.getText().toString().trim());
            } catch (NumberFormatException e) {
                port = -1;
            }
            if (port < 1 || port > 65535) {
                portInput.setError(getString(R.string.server_port_invalid));
                return;
            }

            preferences.edit().putString(App.SERVER_HOST, host).putInt(App.SERVER_PORT, port).apply();
            Toast.makeText(requireContext(), R.string.server_address_saved, Toast.LENGTH_SHORT).show();
        });
    }

    private void chooseDatabaseExportDestination() {
        runFileOperation(R.string.database_export_error, app -> {
            if (!DatabaseFiles.getDatabaseFile().isFile()) {
                showMessage(app, R.string.database_missing);
                return;
            }
            mainHandler.post(() -> {
                if (getView() != null) {
                    exportDatabaseDocument.launch("main.sqlite3");
                }
            });
        });
    }

    private void exportDatabase(@Nullable Uri destination) {
        if (destination == null) {
            return;
        }
        runFileOperation(R.string.database_export_error, app -> {
            File snapshot = File.createTempFile("database-export-", ".sqlite3", app.getCacheDir());
            try {
                DatabaseFiles.exportSnapshot(snapshot);
                try (InputStream input = new FileInputStream(snapshot);
                     OutputStream output = app.getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) {
                        throw new IOException("Could not open destination");
                    }
                    copy(input, output);
                }
            } finally {
                deleteTemporaryFile(snapshot);
            }
            showMessage(app, R.string.database_exported);
        });
    }

    private void confirmDatabaseImport(@Nullable Uri source) {
        if (source == null) {
            return;
        }
        new AlertDialog.Builder(requireContext())
                .setMessage(R.string.database_import_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.database_import, (dialog, which) -> importDatabase(source))
                .show();
    }

    private void importDatabase(Uri source) {
        runFileOperation(R.string.database_import_error, app -> {
            if (DatabaseFiles.serverHasRun()) {
                showMessage(app, R.string.database_server_already_started);
                return;
            }
            File database = DatabaseFiles.getDatabaseFile();
            File staged = File.createTempFile("database-import-", ".sqlite3", database.getParentFile());
            try {
                try (InputStream input = app.getContentResolver().openInputStream(source);
                     OutputStream output = new FileOutputStream(staged)) {
                    if (input == null) {
                        throw new IOException("Could not open source");
                    }
                    DataInputStream data = new DataInputStream(input);
                    byte[] header = new byte[SQLITE_HEADER.length];
                    data.readFully(header);
                    if (!Arrays.equals(header, SQLITE_HEADER)) {
                        throw new IOException("Expected a SQLite database file");
                    }
                    output.write(header);
                    copy(data, output);
                }
                showMessage(app, DatabaseFiles.replace(staged, database)
                        ? R.string.database_imported : R.string.database_server_already_started);
            } finally {
                deleteTemporaryFile(staged);
            }
        });
    }

    private void confirmDatabaseReset() {
        new AlertDialog.Builder(requireContext())
                .setMessage(R.string.database_reset_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.database_reset, (dialog, which) ->
                        runFileOperation(R.string.database_reset_error, app ->
                                showMessage(app, DatabaseFiles.reset()
                                        ? R.string.database_reset_done : R.string.database_server_already_started)))
                .show();
    }

    private static void deleteTemporaryFile(File file) {
        if (!file.delete() && file.exists()) {
            Log.w("ToolsFragment", "Could not delete temporary database");
        }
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
        runFileOperation(errorMessage, app -> operation.run(app, app.serverDataOverride()));
    }

    private void runFileOperation(int errorMessage, FileOperation operation) {
        App app = (App) requireContext().getApplicationContext();
        FILE_IO.execute(() -> {
            try {
                operation.run(app);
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

    private interface FileOperation {
        void run(App app) throws IOException, ErrnoException;
    }
}
