package de.robv.android.xposed.callbacks;

import android.os.Bundle;
import java.io.Serializable;

public abstract class XCallback implements Comparable<XCallback> {
    public static final int PRIORITY_DEFAULT = 50;
    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_HIGHEST = 10000;

    public final int priority;

    public XCallback() {
        this.priority = PRIORITY_DEFAULT;
    }

    public XCallback(int priority) {
        this.priority = priority;
    }

    @Override
    public int compareTo(XCallback other) {
        if (this == other) return 0;
        return Integer.compare(other.priority, this.priority);
    }

    public static abstract class Param {
        private SerializeWrapper extra;

        protected Param() {
        }

        public synchronized Bundle getExtra() {
            if (extra == null) {
                extra = new SerializeWrapper();
            }
            return extra.bundle;
        }

        public Object getObjectExtra(String key) {
            Serializable o = getExtra().getSerializable(key);
            if (o instanceof ObjectHolder) {
                return ((ObjectHolder) o).object;
            }
            return null;
        }

        public void setObjectExtra(String key, Object o) {
            getExtra().putSerializable(key, new ObjectHolder(o));
        }

        private static final class SerializeWrapper {
            final Bundle bundle = new Bundle();
        }

        private static final class ObjectHolder implements Serializable {
            private final transient Object object;

            ObjectHolder(Object object) {
                this.object = object;
            }
        }
    }
}
