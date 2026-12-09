package com.npdep.npps4;

import android.system.ErrnoException;
import android.system.Os;

import com.chaquo.python.Kwarg;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import java.io.File;
import java.io.IOException;

final class DatabaseFiles {
    private DatabaseFiles() {}

    static synchronized boolean serverHasRun() {
        return Python.getInstance().getModule("android_main").get("had_run_once").toBoolean();
    }

    static File getDatabaseFile() throws IOException {
        Python python = Python.getInstance();
        PyObject config = python.getModule("npps4.config.config");
        PyObject url = python.getModule("sqlalchemy.engine").callAttr("make_url",
                config.callAttr("get_database_url"));
        PyObject database = url.get("database");
        if (!"sqlite".equals(url.callAttr("get_backend_name").toString())
                || database == null || database.toString().isEmpty()
                || ":memory:".equals(database.toString())) {
            throw new IOException("NPPS4 is not configured with a SQLite database file");
        }
        File path = new File(database.toString());
        return path.isAbsolute() ? path : new File(config.get("ROOT_DIR").toString(), path.getPath());
    }

    static synchronized void exportSnapshot(File destination) throws IOException {
        String sourceUri = getDatabaseFile().toURI().toASCIIString() + "?mode=ro";
        PyObject sqlite = Python.getInstance().getModule("sqlite3");
        PyObject source = sqlite.callAttr("connect", sourceUri, new Kwarg("uri", true));
        try {
            PyObject snapshot = sqlite.callAttr("connect", destination.getAbsolutePath());
            try {
                source.callAttr("backup", snapshot);
                useDeleteJournal(snapshot);
            } finally {
                snapshot.callAttr("close");
            }
        } finally {
            source.callAttr("close");
        }
    }

    static synchronized boolean replace(File staged, File database)
            throws IOException, ErrnoException {
        if (serverHasRun()) {
            return false;
        }
        if (database.exists() && (new File(database.getPath() + "-wal").exists()
                || new File(database.getPath() + "-journal").exists())) {
            PyObject sqlite = Python.getInstance().getModule("sqlite3");
            PyObject source = sqlite.callAttr("connect", database.getAbsolutePath());
            try {
                useDeleteJournal(source);
            } finally {
                source.callAttr("close");
            }
        }
        deleteSidecars(database);
        Os.rename(staged.getAbsolutePath(), database.getAbsolutePath());
        return true;
    }

    static synchronized boolean reset() throws IOException {
        if (serverHasRun()) {
            return false;
        }
        File database = getDatabaseFile();
        deleteIfPresent(database);
        deleteSidecars(database);
        return true;
    }

    private static void useDeleteJournal(PyObject connection) throws IOException {
        PyObject cursor = connection.callAttr("execute", "PRAGMA journal_mode=DELETE");
        try {
            if (!"delete".equals(cursor.callAttr("fetchone").asList().get(0).toString())) {
                throw new IOException("Could not switch SQLite to DELETE journal mode");
            }
        } finally {
            cursor.callAttr("close");
        }
    }

    private static void deleteSidecars(File database) throws IOException {
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            deleteIfPresent(new File(database.getPath() + suffix));
        }
    }

    private static void deleteIfPresent(File file) throws IOException {
        if (!file.delete() && file.exists()) {
            throw new IOException("Could not delete " + file.getName());
        }
    }
}
