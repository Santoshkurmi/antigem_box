package de.robv.android.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import ai.antigem.box.xposed.ipc.BoxXposedIpc;

/**
 * Virtualized cross-process `XSharedPreferences` for legacy Xposed API 82 modules.
 *
 * Reads local XML preferences when accessible (e.g., module cloned into the same virtual space or
 * world-readable file) and overlays remote preferences hosted by AntiGem Box's
 * [ai.antigem.box.xposed.ipc.BoxXposedBridgeProvider] so modules work reliably across spaces
 * without root.
 */
public class XSharedPreferences implements SharedPreferences {
    private static volatile Context sBridgeContext;

    private final File file;
    private final String packageName;
    private final String prefFileName;
    private final Map<String, Object> values = new HashMap<>();
    private long lastFileModified = -1L;
    private long lastFileLength = -1L;
    private long lastRemoteVersion = -1L;

    public static void attachBridgeContext(Context hostContext) {
        if (hostContext != null) {
            sBridgeContext = hostContext;
        }
    }

    public XSharedPreferences(File prefFile) {
        this.file = prefFile;
        this.packageName = extractPackageFromFile(prefFile);
        this.prefFileName = extractPrefNameFromFile(prefFile);
        reload();
    }

    public XSharedPreferences(String packageName) {
        this(packageName, packageName + "_preferences");
    }

    public XSharedPreferences(String packageName, String prefFileName) {
        this.packageName = packageName != null ? packageName : "";
        this.prefFileName = prefFileName != null ? prefFileName : "";
        this.file = new File("/data/data/" + this.packageName + "/shared_prefs/" + this.prefFileName + ".xml");
        reload();
    }

    private static String extractPackageFromFile(File f) {
        if (f == null) return "";
        File parent = f.getParentFile(); // shared_prefs
        if (parent != null && "shared_prefs".equals(parent.getName()) && parent.getParentFile() != null) {
            return parent.getParentFile().getName();
        }
        return "";
    }

    private static String extractPrefNameFromFile(File f) {
        if (f == null) return "";
        String n = f.getName();
        return n.endsWith(".xml") ? n.substring(0, n.length() - 4) : n;
    }

    public File getFile() {
        return file;
    }

    public boolean makeWorldReadable() {
        return file != null && file.exists() && file.setReadable(true, false);
    }

    public synchronized void reload() {
        Map<String, Object> loaded = new HashMap<>();
        if (file != null && file.isFile() && file.canRead()) {
            loadFromXmlFile(file, loaded);
            lastFileModified = file.lastModified();
            lastFileLength = file.length();
        }
        loadFromRemoteBridge(loaded);
        values.clear();
        values.putAll(loaded);
    }

    public synchronized boolean hasFileChanged() {
        if (file != null && file.isFile() && file.canRead()) {
            if (file.lastModified() != lastFileModified || file.length() != lastFileLength) {
                return true;
            }
        }
        Context ctx = sBridgeContext;
        if (ctx != null && !packageName.isEmpty() && !prefFileName.isEmpty()) {
            try {
                Uri uri = Uri.parse("content://" + BoxXposedIpc.INSTANCE.authority(ctx.getPackageName()));
                Bundle extras = new Bundle();
                extras.putString(BoxXposedIpc.EXTRA_MODULE_PKG, packageName);
                extras.putString(BoxXposedIpc.EXTRA_PREF_NAME, prefFileName);
                Bundle reply = ctx.getContentResolver().call(uri, BoxXposedIpc.METHOD_GET_MODULE_PREFS, null, extras);
                if (reply != null) {
                    long ver = reply.getLong(BoxXposedIpc.EXTRA_PREF_VERSION, -1L);
                    return ver != lastRemoteVersion;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private void loadFromRemoteBridge(Map<String, Object> out) {
        Context ctx = sBridgeContext;
        if (ctx == null || packageName.isEmpty() || prefFileName.isEmpty()) {
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + BoxXposedIpc.INSTANCE.authority(ctx.getPackageName()));
            Bundle extras = new Bundle();
            extras.putString(BoxXposedIpc.EXTRA_MODULE_PKG, packageName);
            extras.putString(BoxXposedIpc.EXTRA_PREF_NAME, prefFileName);
            Bundle reply = ctx.getContentResolver().call(uri, BoxXposedIpc.METHOD_GET_MODULE_PREFS, null, extras);
            if (reply == null) return;
            lastRemoteVersion = reply.getLong(BoxXposedIpc.EXTRA_PREF_VERSION, lastRemoteVersion);
            String jsonStr = reply.getString(BoxXposedIpc.EXTRA_PREFS_JSON);
            if (jsonStr == null || jsonStr.isEmpty()) return;
            JSONObject obj = new JSONObject(jsonStr);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object v = obj.opt(k);
                if (v == null || v == JSONObject.NULL) continue;
                if (v instanceof JSONArray) {
                    JSONArray arr = (JSONArray) v;
                    Set<String> set = new HashSet<>();
                    for (int i = 0; i < arr.length(); i++) {
                        set.add(arr.optString(i));
                    }
                    out.put(k, set);
                } else if (v instanceof Double) {
                    out.put(k, ((Double) v).floatValue());
                } else {
                    out.put(k, v);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loadFromXmlFile(File xmlFile, Map<String, Object> out) {
        try (FileInputStream fis = new FileInputStream(xmlFile)) {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(fis, "UTF-8");
            int ev = p.getEventType();
            String currentSetName = null;
            Set<String> currentSet = null;
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = p.getName();
                    String name = p.getAttributeValue(null, "name");
                    String valAttr = p.getAttributeValue(null, "value");
                    if ("string".equals(tag)) {
                        String text = p.nextText();
                        if (currentSet != null) {
                            currentSet.add(text);
                        } else if (name != null) {
                            out.put(name, text);
                        }
                    } else if ("boolean".equals(tag) && name != null && valAttr != null) {
                        out.put(name, Boolean.parseBoolean(valAttr));
                    } else if ("int".equals(tag) && name != null && valAttr != null) {
                        out.put(name, Integer.parseInt(valAttr));
                    } else if ("long".equals(tag) && name != null && valAttr != null) {
                        out.put(name, Long.parseLong(valAttr));
                    } else if ("float".equals(tag) && name != null && valAttr != null) {
                        out.put(name, Float.parseFloat(valAttr));
                    } else if ("set".equals(tag) && name != null) {
                        currentSetName = name;
                        currentSet = new HashSet<>();
                    }
                } else if (ev == XmlPullParser.END_TAG && "set".equals(p.getName())) {
                    if (currentSetName != null && currentSet != null) {
                        out.put(currentSetName, currentSet);
                    }
                    currentSetName = null;
                    currentSet = null;
                }
                ev = p.next();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public synchronized Map<String, ?> getAll() {
        return Collections.unmodifiableMap(new HashMap<>(values));
    }

    @Override
    public synchronized String getString(String key, String defValue) {
        Object v = values.get(key);
        return v instanceof String ? (String) v : defValue;
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
        Object v = values.get(key);
        return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
    }

    @Override
    public synchronized int getInt(String key, int defValue) {
        Object v = values.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        return defValue;
    }

    @Override
    public synchronized long getLong(String key, long defValue) {
        Object v = values.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        return defValue;
    }

    @Override
    public synchronized float getFloat(String key, float defValue) {
        Object v = values.get(key);
        if (v instanceof Number) return ((Number) v).floatValue();
        return defValue;
    }

    @Override
    public synchronized boolean getBoolean(String key, boolean defValue) {
        Object v = values.get(key);
        return v instanceof Boolean ? (Boolean) v : defValue;
    }

    @Override
    public synchronized boolean contains(String key) {
        return values.containsKey(key);
    }

    @Override
    public Editor edit() {
        throw new UnsupportedOperationException("XSharedPreferences is read-only");
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
    }
}
