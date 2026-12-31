package de.robv.android.xposed;

import java.io.File;

/**
 * Compile-only stub for Xposed/LSPosed XSharedPreferences.
 * Do not package into the app APK (provided by :xposed-stub as compileOnly).
 */
public class XSharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {
        throw new UnsupportedOperationException("STUB");
    }

    public File getFile() {
        throw new UnsupportedOperationException("STUB");
    }

    public boolean makeWorldReadable() {
        throw new UnsupportedOperationException("STUB");
    }

    public boolean hasFileChanged() {
        throw new UnsupportedOperationException("STUB");
    }

    public void reload() {
        throw new UnsupportedOperationException("STUB");
    }

    public boolean contains(String key) {
        throw new UnsupportedOperationException("STUB");
    }

    public boolean getBoolean(String key, boolean defValue) {
        throw new UnsupportedOperationException("STUB");
    }

    public String getString(String key, String defValue) {
        throw new UnsupportedOperationException("STUB");
    }

    public int getInt(String key, int defValue) {
        throw new UnsupportedOperationException("STUB");
    }
}
