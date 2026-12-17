package de.robv.android.xposed.callbacks;

public abstract class XCallback implements Comparable<XCallback> {
    public final int priority;

    public XCallback() {
        this.priority = 50;
    }

    public XCallback(int priority) {
        this.priority = priority;
    }

    @Override
    public int compareTo(XCallback other) {
        return Integer.compare(other.priority, this.priority);
    }

    public static abstract class Param {
        public final Object[] callbacks = null;
    }
}
