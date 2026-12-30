package com.dewitt.cassidypdfstudio;

import android.content.Context;
import android.content.SharedPreferences;

/** Fail-safe prefs (Call Guard v1.2.2 lesson: typed getters can throw
 *  ClassCastException on type-mismatched state — never crash launch). */
final class Store {

    private final SharedPreferences prefs;

    Store(Context ctx) {
        SharedPreferences p = null;
        try {
            p = ctx.getSharedPreferences("cassidy_pdf_studio",
                    Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
        }
        prefs = p;
    }

    String getString(String key, String def) {
        try {
            Object v = prefs == null ? null : prefs.getAll().get(key);
            return v instanceof String ? (String) v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    void putString(String key, String value) {
        try {
            if (prefs != null) prefs.edit().putString(key, value).apply();
        } catch (Throwable ignored) {
        }
    }
}
